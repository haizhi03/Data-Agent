package edu.zsc.ai.domain.service.agent;

import org.springframework.context.MessageSource;

import edu.zsc.ai.domain.service.agent.ErQueryFocusResolver;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;

import edu.zsc.ai.config.ai.ErQueryFocusModelInjector;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.config.ai.AgentManager;
import edu.zsc.ai.config.ai.AgentSkillConfig;
import edu.zsc.ai.config.ai.AgentToolConfig;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.AiModelProperties;
import edu.zsc.ai.config.ai.TerminalToolResultPolicy;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.RequestContext;
import edu.zsc.ai.context.RequestContextInfo;
import edu.zsc.ai.domain.service.agent.runtimecontext.RuntimeContextHandlerChain;
import edu.zsc.ai.domain.service.agent.runtimecontext.RuntimeContextManager;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.CurrentConversationMemoryStrategy;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.DurableFactsStrategy;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.ErQueryFocusStrategy;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.ExplicitReferencesStrategy;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.ResponsePreferencesStrategy;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.ScopeHintsStrategy;
import edu.zsc.ai.domain.service.agent.runtimecontext.strategy.SystemContextStrategy;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptManager;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.service.ai.MemoryContextService;
import edu.zsc.ai.domain.service.ai.model.MemoryPromptContext;
import edu.zsc.ai.domain.service.db.DbConnectionService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConversationMemoryRequestIntegrationTest {

    @AfterEach
    void clearContexts() {
        RequestContext.clear();
        AgentRequestContext.clear();
    }

    @Test
    void chatSessionWorkingMemoryReachesActualModelRequestWithCurrentInput() {
        AtomicReference<ChatRequest> captured = new AtomicReference<>();
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                captured.set(request);
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("done"))
                        .finishReason(FinishReason.STOP)
                        .build());
            }
        };
        ChatMemoryCompressor compressor = mock(ChatMemoryCompressor.class);
        when(compressor.compressIfNeeded(anyLong(), anyString(), anyList()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        AgentManager agentManager = agentManager(model, compressor);
        MemoryContextService memories = mock(MemoryContextService.class);
        when(memories.loadPromptContext(anyLong(), anyLong(), anyString()))
                .thenReturn(MemoryPromptContext.builder()
                        .currentConversationMemory("有效任务状态：只查询 orders")
                        .build());
        ChatSessionFactory sessions = new ChatSessionFactory(
                agentManager.reActAgentProvider(),
                mock(AiConversationService.class),
                mock(DbConnectionService.class),
                catalog(),
                disabledRuntime(),
                memories,
                runtimeContextManager(),
                mock(ConnectionAccessService.class),
                mock(ErQueryFocusResolver.class));
        RequestContext.set(RequestContextInfo.builder().userId(1L).conversationId(9L).build());
        edu.zsc.ai.api.model.request.ChatRequest request = new edu.zsc.ai.api.model.request.ChatRequest();
        request.setConversationId(9L);
        request.setMessage("现在排除取消订单");
        request.setLanguage("zh");

        ChatSession session = sessions.create(request);
        session.startChat()
                .onCompleteResponse(ignored -> { })
                .onError(error -> { throw new AssertionError(error); })
                .start();

        assertNotNull(captured.get());
        String modelInput = captured.get().messages().stream()
                .filter(message -> message instanceof UserMessage)
                .map(message -> ((UserMessage) message).singleText())
                .reduce("", (left, right) -> left + "\n" + right);
        assertTrue(modelInput.contains("有效任务状态：只查询 orders"));
        assertTrue(modelInput.contains("现在排除取消订单"));
    }

    private AgentManager agentManager(StreamingChatModel model, ChatMemoryCompressor compressor) {
        AgentToolConfig tools = mock(AgentToolConfig.class);
        when(tools.resolveMainTools(any(), any())).thenReturn(List.of());
        when(tools.buildToolBundle(any())).thenReturn(new AgentToolConfig.ToolBundle(Map.of(), Set.of()));
        AgentSkillConfig skills = mock(AgentSkillConfig.class);
        when(skills.resolveAvailableSkills(any(), any())).thenReturn(List.of());
        SystemPromptManager prompts = mock(SystemPromptManager.class);
        when(prompts.render(any())).thenReturn(new edu.zsc.ai.domain.service.agent.prompt.PromptRenderResult<>(
                "system policy", Map.of(), 2, "test"));
        return new AgentManager(
                memoryId -> MessageWindowChatMemory.builder().id(memoryId).maxMessages(20).build(),
                tools,
                Map.of("qwen3.6-max-preview", model),
                List.of(),
                skills,
                prompts,
                new TerminalToolResultPolicy(),
                disabledRuntime(),
                compressor,
                new RequestContextPreparer(),
                catalog(), passthroughErQueryFocusInjector());
    }

    private ModelRuntime disabledRuntime() {
        ModelRuntime runtime = mock(ModelRuntime.class);
        when(runtime.enabled()).thenReturn(false);
        return runtime;
    }

    private AiModelCatalog catalog() {
        AiModelCatalog catalog = new AiModelCatalog(new AiModelProperties());
        catalog.initialize();
        return catalog;
    }

    private RuntimeContextManager runtimeContextManager() {
        return new RuntimeContextManager(new RuntimeContextHandlerChain(List.of(
                new SystemContextStrategy(),
                new CurrentConversationMemoryStrategy(),
                new ScopeHintsStrategy(),
                new ResponsePreferencesStrategy(),
                new DurableFactsStrategy(),
                new ExplicitReferencesStrategy(),
                new ErQueryFocusStrategy(mock(MessageSource.class)))));
    }

    private static ErQueryFocusModelInjector passthroughErQueryFocusInjector() {
        ErQueryFocusModelInjector injector = mock(ErQueryFocusModelInjector.class);
        when(injector.inject(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return injector;
    }
}
