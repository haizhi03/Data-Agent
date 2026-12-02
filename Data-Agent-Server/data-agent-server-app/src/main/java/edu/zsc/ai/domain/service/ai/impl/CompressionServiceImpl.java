package edu.zsc.ai.domain.service.ai.impl;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import edu.zsc.ai.agent.memory.context.ConservativeTokenEstimator;
import edu.zsc.ai.agent.memory.context.ContextBudget;
import edu.zsc.ai.agent.memory.context.ToolResultProjector;
import edu.zsc.ai.common.enums.ai.PromptEnum;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.PromptConfig;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.config.ai.model.ProtocolHistory;
import edu.zsc.ai.config.ai.model.ResolvedModelConfig;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.domain.service.ai.CompressionService;
import edu.zsc.ai.domain.service.ai.model.CompressionResult;
import edu.zsc.ai.domain.service.ai.model.CompressionSummary;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class CompressionServiceImpl implements CompressionService {

    private static final int MAX_SUMMARY_OUTPUT_TOKENS = 4_096;

    private final AiModelCatalog aiModelCatalog;
    private final Map<String, ChatModel> chatModelsByName;
    private final ModelRuntime modelRuntime;
    private final ConservativeTokenEstimator tokenEstimator = new ConservativeTokenEstimator();
    private final ToolResultProjector toolResultProjector = new ToolResultProjector(tokenEstimator);

    @Override
    public CompressionResult compress(List<ChatMessage> messages, String previousSummary) {
        boolean runtimeEnabled = modelRuntime.enabled();
        ModelRunSnapshot run = currentRun(runtimeEnabled);
        if (run != null) {
            run.ensureActive();
        }

        ResolvedModelConfig runtimeModel = runtimeEnabled ? run.model(ModelPurpose.COMPRESSION) : null;
        int maxContextTokens = runtimeModel != null ? runtimeModel.maxContextTokens()
                : aiModelCatalog.resolve(aiModelCatalog.compressionModelName()).getMaxContextTokens();
        int outputReserve = outputReserve(runtimeModel, maxContextTokens);
        int safetyMargin = Math.max(64, maxContextTokens / 100);
        long inputBudget = (long) maxContextTokens - outputReserve - safetyMargin;
        if (inputBudget <= 0) {
            throw ContextBudget.contextWindowExceeded();
        }

        List<ChatMessage> projected = toolResultProjector.project(messages,
                (int) Math.min(1_024, Math.max(128, inputBudget / 16)));
        String serializedHistory = ChatMessageSerializer.messagesToJson(ProtocolHistory.forSummary(projected));
        String template = PromptConfig.getPrompt(PromptEnum.COMPRESSION);
        String prompt = String.format(template,
                previousSummary == null || previousSummary.isBlank() ? "无" : previousSummary.trim(),
                serializedHistory);
        UserMessage promptMessage = UserMessage.from(prompt);
        int promptTokens = tokenEstimator.estimateMessage(promptMessage);
        if (promptTokens > inputBudget) {
            throw ContextBudget.contextWindowExceeded();
        }

        ChatModel model = runtimeEnabled ? modelRuntime.chat(ModelPurpose.COMPRESSION)
                : chatModelsByName.get(aiModelCatalog.compressionModelName());
        ChatRequest request = ChatRequest.builder()
                .messages(promptMessage)
                .maxOutputTokens(outputReserve)
                .build();
        if (run != null) {
            run.ensureActive();
        }
        ChatResponse response = model.chat(request);
        if (run != null) {
            run.ensureActive();
        }
        if (response == null || response.finishReason() == FinishReason.LENGTH) {
            throw CompressionSummary.incomplete();
        }
        if (response.aiMessage() == null) {
            throw CompressionSummary.invalid();
        }
        String summary = CompressionSummary.requireValidModelOutput(response.aiMessage().text());
        Integer totalTokens = response.tokenUsage() != null ? response.tokenUsage().totalTokenCount() : null;
        Integer outputTokens = response.tokenUsage() != null ? response.tokenUsage().outputTokenCount() : null;

        log.debug("Compressed {} messages into summary ({} chars, totalTokens={}, outputTokens={})",
                messages.size(), summary.length(), totalTokens, outputTokens);
        return new CompressionResult(summary, totalTokens, outputTokens);
    }

    private ModelRunSnapshot currentRun(boolean runtimeEnabled) {
        if (runtimeEnabled) {
            return modelRuntime.currentRun();
        }
        AgentRequestContextInfo context = AgentRequestContext.snapshot();
        return context == null ? null : context.getModelRunSnapshot();
    }

    private int outputReserve(ResolvedModelConfig model, int maxContextTokens) {
        Integer configured = model == null || model.options() == null ? null : model.options().maxOutputTokens();
        int requested = configured != null && configured > 0 ? configured : MAX_SUMMARY_OUTPUT_TOKENS;
        return Math.max(1, Math.min(Math.min(requested, MAX_SUMMARY_OUTPUT_TOKENS), maxContextTokens / 4));
    }
}
