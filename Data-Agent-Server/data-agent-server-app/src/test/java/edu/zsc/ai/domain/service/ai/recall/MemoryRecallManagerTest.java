package edu.zsc.ai.domain.service.ai.recall;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MemoryRecallManagerTest {

    @Mock
    private MemoryRecallQueryPlanner queryPlanner;

    @Mock
    private MemoryRecallHandlerChain handlerChain;

    @Mock
    private MemoryRecallPostProcessor postProcessor;

    @Test
    void recall_plansQueriesDispatchesEachQueryAndPostProcessesMergedItems() {
        MemoryRecallManager manager = new MemoryRecallManager(queryPlanner, handlerChain, postProcessor);
        MemoryRecallContext context = MemoryRecallContext.builder()
                .conversationId(7L)
                .queryText("find preference")
                .recallMode(MemoryRecallMode.PROMPT)
                .build();
        MemoryRecallQuery userQuery = new MemoryRecallQuery("user", "planned_user", "USER", 7L, "find preference", null, null, null,
                MemoryRecallMode.PROMPT, MemoryRecallQueryStrategy.HYBRID, 0);
        MemoryRecallQuery conversationQuery = new MemoryRecallQuery("conversation", "planned_conversation", "CONVERSATION", 7L, "find preference", null, null, null,
                MemoryRecallMode.PROMPT, MemoryRecallQueryStrategy.BROWSE, 1);
        MemoryRecallItem userItem = MemoryRecallItem.builder().id(1L).scope("USER").content("User memory").build();
        MemoryRecallItem conversationItem = MemoryRecallItem.builder().id(2L).scope("CONVERSATION").content("Conversation memory").build();
        MemoryRecallResult expected = MemoryRecallResult.builder().items(List.of(userItem, conversationItem)).build();

        when(queryPlanner.plan(eq(context))).thenReturn(List.of(userQuery, conversationQuery));
        when(handlerChain.handle(userQuery)).thenReturn(List.of(userItem));
        when(handlerChain.handle(conversationQuery)).thenReturn(List.of(conversationItem));
        when(postProcessor.process(eq(context), anyList())).thenReturn(expected);

        MemoryRecallResult result = manager.recall(context);

        assertSame(expected, result);
        verify(queryPlanner).plan(context);
        verify(handlerChain).handle(userQuery);
        verify(handlerChain).handle(conversationQuery);
        verify(postProcessor).process(eq(context), eq(List.of(conversationItem, userItem)));
    }    @Test
    void semanticTimeoutReturnsPreferencesAndPreservesCallerContext() throws Exception {
        var properties = new edu.zsc.ai.config.ai.MemoryProperties();
        properties.getRetrieval().setTimeoutMillis(60);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var context = MemoryRecallContext.builder().conversationId(7L).queryText("player").build();
        var semantic = new MemoryRecallQuery("semantic", "test", "USER", 7L, "player", null, null, 0D,
                MemoryRecallMode.PROMPT, MemoryRecallQueryStrategy.SEMANTIC, 0);
        var browse = new MemoryRecallQuery("preferences", "test", "USER", 7L, "player", "PREFERENCE", null, 0D,
                MemoryRecallMode.PROMPT, MemoryRecallQueryStrategy.BROWSE, 1);
        var preference = MemoryRecallItem.builder().id(1L).scope("USER").content("中文").build();
        when(queryPlanner.plan(context)).thenReturn(List.of(semantic, browse));
        when(handlerChain.handle(browse)).thenReturn(List.of(preference));
        when(handlerChain.handle(semantic)).thenAnswer(call -> {
            org.junit.jupiter.api.Assertions.assertEquals(42L, edu.zsc.ai.context.RequestContext.getUserId());
            entered.countDown(); release.await(3, java.util.concurrent.TimeUnit.SECONDS); return List.of();
        });
        var manager = new MemoryRecallManager(queryPlanner, handlerChain, new MemoryRecallPostProcessor(), properties, executor);
        edu.zsc.ai.context.RequestContext.set(edu.zsc.ai.context.RequestContextInfo.builder().userId(42L).conversationId(7L).build());
        try {
            long started = System.nanoTime();
            var result = manager.recall(context);
            long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            org.junit.jupiter.api.Assertions.assertTrue(elapsed < 1000, "A slow semantic request must not block foreground chat");
            org.junit.jupiter.api.Assertions.assertEquals(List.of(1L), result.getItems().stream().map(MemoryRecallItem::getId).toList());
            org.junit.jupiter.api.Assertions.assertTrue(entered.await(1, java.util.concurrent.TimeUnit.SECONDS));
            org.junit.jupiter.api.Assertions.assertEquals(42L, edu.zsc.ai.context.RequestContext.getUserId());
        } finally {
            release.countDown(); executor.shutdownNow(); edu.zsc.ai.context.RequestContext.clear();
        }
    }


}
