package edu.zsc.ai.domain.service.agent;

import dev.langchain4j.invocation.InvocationParameters;
import edu.zsc.ai.agent.PreparedReActAgent;
import edu.zsc.ai.agent.ReActAgent;
import edu.zsc.ai.agent.ReActAgentProvider;
import edu.zsc.ai.agent.memory.MemoryIdUtil;
import edu.zsc.ai.api.model.request.ChatRequest;
import edu.zsc.ai.common.constant.ChatErrorConstants;
import edu.zsc.ai.common.constant.InvocationContextConstant;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.common.enums.ai.AgentTypeEnum;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.model.ModelIntegrationException;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.context.RequestContext;
import edu.zsc.ai.context.RequestContextInfo;
import edu.zsc.ai.api.model.request.ErQueryFocus;
import edu.zsc.ai.common.constant.ResponseCode;
import edu.zsc.ai.common.constant.ResponseMessageKey;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.entity.ai.AiConversation;
import edu.zsc.ai.domain.service.agent.runtimecontext.RuntimeContextAssemblyContext;
import edu.zsc.ai.domain.service.agent.runtimecontext.RuntimeContextManager;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.ConnectionSummary;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.service.ai.MemoryContextService;
import edu.zsc.ai.domain.service.ai.model.MemoryPromptContext;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;
import edu.zsc.ai.domain.service.db.DbConnectionService;
import edu.zsc.ai.util.ConnectionIdUtil;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Prepares all state needed before an agent invocation:
 * model resolution, agent-mode setup, conversation creation,
 * memory-id construction, and context snapshot.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatSessionFactory {

    private final ReActAgentProvider reActAgentProvider;
    private final AiConversationService aiConversationService;
    private final DbConnectionService dbConnectionService;
    private final AiModelCatalog aiModelCatalog;
    private final ModelRuntime modelRuntime;
    private final MemoryContextService memoryContextService;
    private final RuntimeContextManager runtimeContextManager;
    private final ConnectionAccessService connectionAccessService;
    private final ErQueryFocusResolver erQueryFocusResolver;

    /**
     * Build a ChatSession from an incoming ChatRequest.
     */
    public ChatSession create(ChatRequest request) {
        RequestContextInfo previousRequestContext = RequestContext.snapshot();
        AgentRequestContextInfo previousAgentRequestContext = AgentRequestContext.snapshot();
        try {
            ModelRunSnapshot modelRun = modelRuntime.enabled() ? request.getThinkingMode()==null
                    ? modelRuntime.prepare(request.getModelConfigId(),request.getModel())
                    : modelRuntime.prepare(request.getModelConfigId(),request.getModel(),request.getThinkingMode()) : null;
            if (modelRun == null && request.getThinkingMode() != null) throw ModelIntegrationException.capability();
            if (modelRun == null && request.getModelConfigId() != null && !request.getModelConfigId().isBlank()) throw ModelIntegrationException.unavailable();
            AgentModeEnum agentMode = AgentModeEnum.fromRequest(request.getAgentType());
            // Explain mode may bind a dedicated model; use it for the memory id and prompt context
            // so the session consistently refers to the model that actually answers.
            ModelPurpose mainPurpose = agentMode == AgentModeEnum.EXPLAIN
                    ? ModelPurpose.EXPLAIN : ModelPurpose.MAIN_CHAT;
            String modelName = modelRun == null
                    ? resolveModel(request.getModel())
                    : modelRun.model(mainPurpose).modelConfigId();
            AgentRequestContext.set(AgentRequestContextInfo.builder()
                    .agentMode(agentMode.getCode())
                    .agentType(AgentTypeEnum.MAIN.getCode())
                    .modelName(modelName)
                    .modelRunSnapshot(modelRun)
                    .language(request.getLanguage())
                    .build());

            Long conversationId = ensureConversation(request);
            RequestContext.updateConversationId(conversationId);
            PreparedReActAgent prepared = reActAgentProvider.getAgent(modelName, request.getLanguage(), agentMode.getCode());
            ReActAgent agent = prepared.agent();

            String memoryId = MemoryIdUtil.build(RequestContext.getUserId(), conversationId, modelName);

            List<ConnectionSummary> connections = dbConnectionService.getAllConnections().stream()
                    .map(conn -> new ConnectionSummary(conn.getId(), conn.getName(), conn.getDbType()))
                    .toList();

            Map<String, Object> invocationContext = buildInvocationContext();
            String readableConnCsv = ConnectionIdUtil.toCsv(
                    connections.stream().map(ConnectionSummary::id).filter(Objects::nonNull).toList());
            if (readableConnCsv != null) {
                invocationContext.put(InvocationContextConstant.READABLE_CONNECTION_IDS, readableConnCsv);
            }
            InvocationParameters parameters = InvocationParameters.from(invocationContext);
            String userMessage = rememberErFocus(request);
            RequestContextInfo requestContextSnapshot = RequestContext.snapshot();
            AgentRequestContextInfo agentRequestContextSnapshot = AgentRequestContext.snapshot();

            return new ChatSession(modelName, agentMode, agent, memoryId,
                    enrichUserMessage(request, conversationId, userMessage), parameters, conversationId,
                    requestContextSnapshot, agentRequestContextSnapshot);
        } finally {
            restoreContexts(previousRequestContext, previousAgentRequestContext);
        }
    }

    /**
     * Build a follow-up ChatSession for Plan-mode continuation,
     * reusing the conversation and model from the original session.
     */
    public ChatSession createPlanContinuation(ChatSession original, ChatRequest request) {
        RequestContextInfo previousRequestContext = RequestContext.snapshot();
        AgentRequestContextInfo previousAgentRequestContext = AgentRequestContext.snapshot();
        try {
            if (original.requestContextSnapshot() != null) {
                RequestContext.set(original.requestContextSnapshot());
            } else {
                RequestContext.clear();
            }

            AgentRequestContextInfo planAgentContext = original.agentRequestContextSnapshot() != null
                    ? original.agentRequestContextSnapshot().toBuilder()
                    .agentMode(AgentModeEnum.PLAN.getCode())
                    .build()
                    : AgentRequestContextInfo.builder()
                    .agentMode(AgentModeEnum.PLAN.getCode())
                    .agentType(AgentTypeEnum.MAIN.getCode())
                    .modelName(original.modelName())
                    .language(request.getLanguage())
                    .build();
            AgentRequestContext.set(planAgentContext);

            PreparedReActAgent planPrepared = reActAgentProvider.getAgent(
                    original.modelName(), request.getLanguage(), AgentModeEnum.PLAN.getCode());
            ReActAgent planAgent = planPrepared.agent();
            List<ConnectionSummary> planConnections = dbConnectionService.getAllConnections().stream()
                    .map(conn -> new ConnectionSummary(conn.getId(), conn.getName(), conn.getDbType()))
                    .toList();
            Map<String, Object> planInvocation = buildInvocationContext();
            String planReadableCsv = ConnectionIdUtil.toCsv(
                    planConnections.stream().map(ConnectionSummary::id).filter(Objects::nonNull).toList());
            if (planReadableCsv != null) {
                planInvocation.put(InvocationContextConstant.READABLE_CONNECTION_IDS, planReadableCsv);
            }
            InvocationParameters planParams = InvocationParameters.from(planInvocation);
            String continuation = "Continue analyzing the user's request and create a structured execution plan.";

            return new ChatSession(original.modelName(), AgentModeEnum.PLAN, planAgent,
                    original.memoryId(), enrichUserMessage(request, original.conversationId(), continuation), planParams,
                    original.conversationId(), RequestContext.snapshot(), AgentRequestContext.snapshot());
        } finally {
            restoreContexts(previousRequestContext, previousAgentRequestContext);
        }
    }

    private String enrichUserMessage(ChatRequest request, Long conversationId, String userMessage) {
        try {
            MemoryPromptContext memoryContext = memoryContextService.loadPromptContext(
                    RequestContext.getUserId(), conversationId, request.getMessage());
            RuntimeContextAssemblyContext assemblyContext = RuntimeContextAssemblyContext.builder()
                    .language(request.getLanguage())
                    .currentDate(LocalDate.now())
                    .timezone(ZoneId.systemDefault().getId())
                    .memoryPromptContext(memoryContext == null ? MemoryPromptContext.builder().build() : memoryContext)
                    .userMentions(request.getUserMentions() == null ? List.of() : request.getUserMentions())
                    .build();
            var rendered = runtimeContextManager.render(assemblyContext);
            if (rendered == null || rendered.renderedPrompt() == null || rendered.renderedPrompt().isBlank()) {
                return userMessage;
            }
            return rendered.renderedPrompt()
                    + "\n\n---\n当前用户原文（唯一当前任务事实与范围，优先于上述派生上下文）：\n"
                    + userMessage;
        } catch (Exception e) {
            log.warn("Failed to render runtime context, sending original user message: conversationId={}",
                    conversationId, e);
            return userMessage;
        }
    }

    private String rememberErFocus(ChatRequest request) {
        ErQueryFocus focus = request.getErFocus();
        if (focus == null || focus.getTables() == null || focus.getTables().isEmpty()) {
            return request.getMessage();
        }
        if (focus.getConnectionId() == null) {
            throw new BusinessException(ResponseCode.PARAM_ERROR, ResponseMessageKey.CONNECTION_ACCESS_DENIED_MESSAGE);
        }
        connectionAccessService.assertReadable(focus.getConnectionId());
        ErQueryFocus resolved = erQueryFocusResolver.resolve(focus);
        AgentRequestContextInfo current = AgentRequestContext.get();
        if (current != null) {
            AgentRequestContext.set(current.toBuilder().erFocus(resolved).build());
        }
        return request.getMessage();
    }

    private String resolveModel(String model) {
        try {
            return aiModelCatalog.resolve(model).getModelName();
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    ChatErrorConstants.UNKNOWN_MODEL_PREFIX + model, e);
        }
    }

    private Long ensureConversation(ChatRequest request) {
        if (Objects.nonNull(request.getConversationId())) {
            return request.getConversationId();
        }
        Long userId = RequestContext.getUserId();
        AiConversation conversation = aiConversationService.createConversation(userId, request.getMessage());
        request.setConversationId(conversation.getId());
        RequestContext.updateConversationId(conversation.getId());
        log.info("Created new conversation: id={}", conversation.getId());
        return conversation.getId();
    }

    private Map<String, Object> buildInvocationContext() {
        Map<String, Object> invocationContext = new HashMap<>(RequestContext.toMap());
        invocationContext.putAll(AgentRequestContext.toMap());
        return invocationContext;
    }

    private void restoreContexts(RequestContextInfo previousRequestContext,
                                 AgentRequestContextInfo previousAgentRequestContext) {
        if (previousRequestContext != null) {
            RequestContext.set(previousRequestContext);
        } else {
            RequestContext.clear();
        }

        if (previousAgentRequestContext != null) {
            AgentRequestContext.set(previousAgentRequestContext);
        } else {
            AgentRequestContext.clear();
        }
    }
}
