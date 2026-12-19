package edu.zsc.ai.config.ai;

import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import edu.zsc.ai.agent.PreparedReActAgent;
import edu.zsc.ai.agent.ReActAgent;
import edu.zsc.ai.agent.ReActAgentProvider;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.MemoryIdInfo;
import edu.zsc.ai.agent.memory.MemoryIdUtil;
import edu.zsc.ai.agent.memory.context.ContextBudget;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.common.enums.ai.AgentTypeEnum;
import edu.zsc.ai.common.enums.ai.PromptEnum;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptAssemblyContext;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptManager;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
@Slf4j
@RequiredArgsConstructor
public class AgentManager {

    private final ChatMemoryProvider chatMemoryProvider;
    private final AgentToolConfig agentToolConfig;
    private final Map<String, StreamingChatModel> modelsByName;
    private final List<Object> agentTools;
    private final AgentSkillConfig agentSkillConfig;
    private final SystemPromptManager systemPromptManager;
    private final TerminalToolResultPolicy terminalToolResultPolicy;
    private final ModelRuntime modelRuntime;
    private final ChatMemoryCompressor chatMemoryCompressor;
    private final RequestContextPreparer requestContextPreparer;
    private final AiModelCatalog aiModelCatalog;
    private final ErQueryFocusModelInjector erQueryFocusModelInjector;

    @Bean
    @Primary
    public ReActAgentProvider reActAgentProvider() {
        return (modelName, language, agentMode) -> {
            AgentModeEnum mode = AgentModeEnum.fromRequest(agentMode);
            PromptEnum promptLanguage = resolveMainPrompt(language, mode);
            ModelPurpose purpose = ModelPurpose.forMainAgent(mode);
            StreamingChatModel model = modelRuntime.enabled()
                    ? modelRuntime.streaming(purpose)
                    : modelsByName.get(modelName);
            if (model == null) {
                throw new IllegalArgumentException(
                        "No StreamingChatModel configured for model=" + modelName);
            }
            log.info("Create MainAgent dynamically: model={}, language={}, mode={}",
                    modelName, promptLanguage.getCode(), mode.getCode());
            String systemPrompt = systemPromptManager.render(SystemPromptAssemblyContext.builder()
                            .promptEnum(promptLanguage)
                            .agentType(AgentTypeEnum.MAIN)
                            .agentMode(mode)
                            .modelName(modelName)
                            .language(promptLanguage.getCode())
                            .availableSkills(agentSkillConfig.resolveAvailableSkills(AgentTypeEnum.MAIN, mode))
                            .build())
                    .renderedPrompt();
            return new PreparedReActAgent(buildMainAgent(model, modelName, mode, purpose, systemPrompt),
                    systemPrompt, promptLanguage);
        };
    }

    private ReActAgent buildMainAgent(StreamingChatModel model,
                                      String modelName,
                                      AgentModeEnum mode,
                                      ModelPurpose purpose,
                                      String systemPrompt) {
        AgentToolConfig.ToolBundle toolBundle = agentToolConfig.buildMainToolBundle(agentTools, mode);
        StreamingChatModel effectiveModel = new TerminalToolAwareStreamingChatModel(
                model, terminalToolResultPolicy, erQueryFocusModelInjector);
        var context = AgentRequestContext.snapshot();
        ModelRunSnapshot modelRun = context == null ? null : context.getModelRunSnapshot();

        return AiServices.builder(ReActAgent.class)
                .streamingChatModel(effectiveModel)
                .systemMessage(systemPrompt)
                .chatMemoryProvider(chatMemoryProvider)
                .chatRequestTransformer((request, memoryId) -> prepareRequest(request, memoryId, modelName, modelRun, purpose))
                .tools(toolBundle.executors(), toolBundle.immediateReturnToolNames())
                .build();
    }

    private ChatRequest prepareRequest(ChatRequest request, Object memoryId, String fallbackModelName,
                                       ModelRunSnapshot modelRun, ModelPurpose purpose) {
        MemoryIdInfo idInfo = MemoryIdUtil.parse(memoryId);
        String modelName = idInfo == null || idInfo.modelName() == null ? fallbackModelName : idInfo.modelName();
        ChatRequest effective = request;
        if (idInfo != null) {
            effective = request.toBuilder().messages(chatMemoryCompressor.compressIfNeeded(
                    idInfo.conversationId(), modelName, request.messages())).build();
        }
        var budget = modelRun == null
                ? resolveBudget(modelName, purpose)
                : ContextBudget.forModel(modelRun.model(purpose));
        var prepared = requestContextPreparer.prepareDetailed(effective, budget);
        if (modelRun != null) {
            modelRun.recordContextTokens(purpose, prepared.inputTokens().tokens());
        }
        return prepared.request();
    }

    private ContextBudget resolveBudget(String modelName, ModelPurpose purpose) {
        var context = AgentRequestContext.snapshot();
        if (modelRuntime.enabled() && context != null && context.getModelRunSnapshot() != null) {
            return ContextBudget.forModel(context.getModelRunSnapshot().model(purpose));
        }
        return ContextBudget.forLegacyModel(aiModelCatalog.resolve(modelName).getMaxContextTokens());
    }

    /**
     * Cache key format: modelName::language::mode::agentType
     */
    static String buildCacheKey(String modelName, String language, String mode, AgentTypeEnum agentType) {
        return modelName + "::" + language + "::" + mode + "::" + agentType.getCode();
    }

    private PromptEnum resolveMainPrompt(String language, AgentModeEnum mode) {
        return switch (mode) {
            case PLAN -> PromptEnum.ZH_PLAN;
            case EXPLAIN -> PromptEnum.ZH_EXPLAIN;
            default -> PromptEnum.ZH;
        };
    }
}
