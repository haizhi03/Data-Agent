package edu.zsc.ai.domain.service.agent;

import org.springframework.context.MessageSource;

import edu.zsc.ai.domain.service.agent.ErQueryFocusResolver;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;

import dev.langchain4j.service.TokenStream;
import edu.zsc.ai.agent.PreparedReActAgent;
import edu.zsc.ai.agent.ReActAgent;
import edu.zsc.ai.agent.ReActAgentProvider;
import edu.zsc.ai.api.model.request.ChatRequest;
import edu.zsc.ai.api.model.request.ChatUserMention;
import edu.zsc.ai.common.enums.ai.PromptEnum;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.config.ai.model.ResolvedModelConfig;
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
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.service.ai.MemoryContextService;
import edu.zsc.ai.domain.service.ai.model.MemoryPromptContext;
import edu.zsc.ai.domain.service.ai.recall.MemoryRecallItem;
import edu.zsc.ai.domain.service.ai.recall.MemoryRecallResult;
import edu.zsc.ai.domain.service.db.DbConnectionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatSessionRuntimeContextTest {

    @AfterEach
    void clearContexts() {
        RequestContext.clear();
        AgentRequestContext.clear();
    }

    @Test
    void create_sendsTransientContextAndOriginalInputAsFinalUserMessage() {
        ModelRuntime runtime = mock(ModelRuntime.class);
        when(runtime.enabled()).thenReturn(true);
        ResolvedModelConfig config = mock(ResolvedModelConfig.class);
        when(config.modelConfigId()).thenReturn("main-model");
        ModelRunSnapshot run = new ModelRunSnapshot(Map.of(ModelPurpose.MAIN_CHAT, config), 64);
        when(runtime.prepare(null, null)).thenReturn(run);

        ReActAgent agent = mock(ReActAgent.class);
        TokenStream tokenStream = mock(TokenStream.class);
        when(agent.chat(anyString(), anyString(), any())).thenReturn(tokenStream);
        ReActAgentProvider provider = mock(ReActAgentProvider.class);
        when(provider.getAgent(anyString(), any(), anyString()))
                .thenReturn(new PreparedReActAgent(agent, "system policy", PromptEnum.ZH));
        DbConnectionService databases = mock(DbConnectionService.class);
        when(databases.getAllConnections()).thenReturn(List.of());

        String originalInput = "继续分析 orders";
        MemoryContextService memoryContextService = mock(MemoryContextService.class);
        when(memoryContextService.loadPromptContext(42L, 9L, originalInput))
                .thenReturn(MemoryPromptContext.builder()
                        .currentConversationMemory("当前目标：统计订单；旧范围：staging_orders")
                        .recallResult(MemoryRecallResult.builder()
                                .items(List.of(MemoryRecallItem.builder()
                                        .id(7L)
                                        .memoryType("PREFERENCE")
                                        .subType("LANGUAGE_PREFERENCE")
                                        .content("使用中文回答")
                                        .score(0.98)
                                        .build()))
                                .build())
                        .build());

        ChatSessionFactory factory = new ChatSessionFactory(
                provider,
                mock(AiConversationService.class),
                databases,
                mock(AiModelCatalog.class),
                runtime,
                memoryContextService,
                runtimeContextManager(),
                mock(ConnectionAccessService.class),
                mock(ErQueryFocusResolver.class));
        RequestContext.set(RequestContextInfo.builder().userId(42L).conversationId(9L).build());

        ChatRequest request = new ChatRequest();
        request.setConversationId(9L);
        request.setMessage(originalInput);
        request.setLanguage("zh");
        request.setUserMentions(List.of(ChatUserMention.builder()
                .token("@orders")
                .objectType("TABLE")
                .connectionId(12L)
                .connectionName("main")
                .schemaName("public")
                .objectName("orders")
                .build()));

        ChatSession session = factory.create(request);
        String finalUserMessage = session.enrichedMessage();

        assertTrue(finalUserMessage.contains("当前目标：统计订单；旧范围：staging_orders"));
        assertTrue(finalUserMessage.contains("唯一当前任务事实与范围"));
        assertTrue(finalUserMessage.contains("使用中文回答"));
        assertTrue(finalUserMessage.contains("token: @orders"));
        assertTrue(finalUserMessage.contains("今天：" + LocalDate.now()));
        assertTrue(finalUserMessage.contains("时区：" + ZoneId.systemDefault().getId()));
        assertTrue(finalUserMessage.endsWith(originalInput));

        assertEquals(tokenStream, session.startChat());
        verify(agent).chat(eq(session.memoryId()), eq(finalUserMessage), any());
    }

    private RuntimeContextManager runtimeContextManager() {
        RuntimeContextHandlerChain chain = new RuntimeContextHandlerChain(List.of(
                new SystemContextStrategy(),
                new CurrentConversationMemoryStrategy(),
                new ScopeHintsStrategy(),
                new ResponsePreferencesStrategy(),
                new DurableFactsStrategy(),
                new ExplicitReferencesStrategy(),
                        new ErQueryFocusStrategy(mock(MessageSource.class))));
        return new RuntimeContextManager(chain);
    }
}
