package edu.zsc.ai.config.ai;

import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.service.AiServices;
import edu.zsc.ai.agent.PreparedReActAgent;
import edu.zsc.ai.agent.ReActAgent;
import edu.zsc.ai.agent.ReActAgentProvider;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.common.enums.ai.AgentTypeEnum;
import edu.zsc.ai.common.enums.ai.PromptEnum;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRuntime;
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
    private final ErQueryFocusModelInjector erQueryFocusModelInjector;

    @Bean
    @Primary
    public ReActAgentProvider reActAgentProvider() {
        return (modelName, language, agentMode) -> {
            AgentModeEnum mode = AgentModeEnum.fromRequest(agentMode);
            PromptEnum promptLanguage = resolveMainPrompt(language, mode);
            StreamingChatModel model = modelRuntime.enabled()
                    ? modelRuntime.streaming(mode == AgentModeEnum.EXPLAIN
                            ? ModelPurpose.EXPLAIN : ModelPurpose.MAIN_CHAT)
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
            return new PreparedReActAgent(buildMainAgent(model, mode, systemPrompt), systemPrompt, promptLanguage);
        };
    }

    private ReActAgent buildMainAgent(StreamingChatModel model,
                                      AgentModeEnum mode,
                                      String systemPrompt) {
        AgentToolConfig.ToolBundle toolBundle = agentToolConfig.buildMainToolBundle(agentTools, mode);
        StreamingChatModel effectiveModel = new TerminalToolAwareStreamingChatModel(
                model, terminalToolResultPolicy, erQueryFocusModelInjector);

        return AiServices.builder(ReActAgent.class)
                .streamingChatModel(effectiveModel)
                .systemMessage(systemPrompt)
                .chatMemoryProvider(chatMemoryProvider)
                .tools(toolBundle.executors(), toolBundle.immediateReturnToolNames())
                .build();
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
