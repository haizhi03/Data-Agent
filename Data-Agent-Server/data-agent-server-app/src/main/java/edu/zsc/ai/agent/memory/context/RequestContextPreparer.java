package edu.zsc.ai.agent.memory.context;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
public class RequestContextPreparer {

    private final ConservativeTokenEstimator tokenEstimator;
    private final ToolResultProjector toolResultProjector;

    public RequestContextPreparer() {
        this(new ConservativeTokenEstimator());
    }

    public RequestContextPreparer(ConservativeTokenEstimator tokenEstimator) {
        this.tokenEstimator = tokenEstimator;
        this.toolResultProjector = new ToolResultProjector(tokenEstimator);
    }

    public ChatRequest prepare(ChatRequest request, ContextBudget budget) {
        return prepareDetailed(request, budget).request();
    }

    public ChatRequest prepare(ChatRequest request, Object memoryId, ContextBudget budget) {
        return prepare(request, budget);
    }

    public RequestPreparationResult prepareDetailed(ChatRequest request, ContextBudget budget) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(budget, "budget");
        AgentRequestContextInfo context = AgentRequestContext.snapshot();
        ModelRunSnapshot run = context == null ? null : context.getModelRunSnapshot();
        if (run != null) {
            run.ensureActive();
        }
        ContextBudget effectiveBudget = request.maxOutputTokens() != null
                && request.maxOutputTokens() > budget.outputReserveTokens()
                ? ContextBudget.of(budget.maxContextTokens(), request.maxOutputTokens(),
                        budget.safetyMarginTokens(), budget.dynamicContextTokens())
                : budget;

        List<ChatMessage> projected = toolResultProjector.project(
                request.messages(), effectiveBudget.projectionTokensPerToolResult());
        boolean changed = !projected.equals(request.messages());
        ChatRequest prepared = changed ? request.toBuilder().messages(projected).build() : request;

        List<ChatMessage> history = new ArrayList<>();
        long fixed = 0;
        for (ChatMessage message : projected) {
            if (message instanceof SystemMessage) {
                fixed += tokenEstimator.estimateMessage(message);
            } else {
                history.add(message);
            }
        }
        fixed += tokenEstimator.estimateToolSpecifications(prepared.toolSpecifications());
        TokenEstimate fixedTokens = TokenEstimate.conservative(fixed);
        TokenEstimate historyTokens = TokenEstimate.conservative(tokenEstimator.estimateMessages(history));
        int remaining = effectiveBudget.remainingHistoryTokens(fixedTokens.tokens());
        if (remaining < historyTokens.tokens()) {
            throw ContextBudget.contextWindowExceeded();
        }
        return new RequestPreparationResult(prepared,
                TokenEstimate.conservative((long) fixedTokens.tokens() + historyTokens.tokens()),
                fixedTokens, historyTokens, remaining, changed);
    }
}
