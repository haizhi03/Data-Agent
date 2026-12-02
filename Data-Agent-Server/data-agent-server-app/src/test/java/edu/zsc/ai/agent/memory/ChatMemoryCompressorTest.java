package edu.zsc.ai.agent.memory;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import edu.zsc.ai.agent.memory.context.ConservativeTokenEstimator;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.AiModelProperties;
import edu.zsc.ai.config.ai.model.ModelIntegrationException;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.config.ai.model.ResolvedModelConfig;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.domain.model.entity.ai.AiConversation;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.service.ai.AiMessageService;
import edu.zsc.ai.domain.service.ai.CompressionService;
import edu.zsc.ai.domain.service.ai.model.CompressionDoneMetadata;
import edu.zsc.ai.domain.service.ai.model.CompressionResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatMemoryCompressorTest {

    private final AiConversationService aiConversationService = mock(AiConversationService.class);
    private final AiMessageService aiMessageService = mock(AiMessageService.class);
    private final CompressionService compressionService = mock(CompressionService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final ConservativeTokenEstimator tokenEstimator = new ConservativeTokenEstimator();
    private final ModelRunSnapshot run;

    private final ChatMemoryCompressor compressor;

    ChatMemoryCompressorTest() {
        AiModelProperties modelProperties = new AiModelProperties();
        AiModelCatalog aiModelCatalog = new AiModelCatalog(modelProperties);
        aiModelCatalog.initialize();
        ResolvedModelConfig mainModel = mock(ResolvedModelConfig.class);
        when(mainModel.maxContextTokens()).thenReturn(10_000);
        when(mainModel.memoryThreshold()).thenReturn(1);
        run = new ModelRunSnapshot(Map.of(ModelPurpose.MAIN_CHAT, mainModel), 64);
        AgentRequestContext.set(AgentRequestContextInfo.builder().modelRunSnapshot(run).build());
        compressor = new ChatMemoryCompressor(
                aiConversationService,
                aiMessageService,
                compressionService,
                eventPublisher,
                aiModelCatalog
        );
    }

    @AfterEach
    void clearContext() {
        AgentRequestContext.clear();
    }

    @Test
    void compressIfNeeded_estimatesWholeCompressedViewInsteadOfUsingSummaryOutputTokens() {
        Long conversationId = 415L;
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：compressed",
                4821,
                1350
        ));
        List<ChatMessage> messages = longUsers("u1", "u2", "u3", "u4");

        List<ChatMessage> result = compressor.compressIfNeeded(conversationId, "qwen3-max-2026-01-23", messages);

        int expectedEstimate = tokenEstimator.estimateMessages(result);
        assertNotEquals(1350, expectedEstimate);
        verify(aiMessageService).replaceConversationMessages(conversationId, result);
        verify(aiConversationService).updateTokenCount(conversationId, expectedEstimate);
        assertEquals(2, result.size());
        assertTrue(ChatMemoryCompressor.isCompactionContextMessage(result.get(0)));
        SystemMessage compactionContext = assertInstanceOf(SystemMessage.class, result.get(0));
        assertTrue(compactionContext.text().contains(CompactionContextSupport.PREAMBLE));
        assertTrue(compactionContext.text().contains("Summary:\n## Current handoff\n- 任务：compressed"));
        assertTrue(compactionContext.text().contains(CompactionContextSupport.RECENT_MESSAGES_PRESERVED));
        assertTrue(compactionContext.text().contains(CompactionContextSupport.DIRECT_RESUME));
        assertTrue(((UserMessage) result.get(1)).singleText().startsWith("u4"));
    }

    @Test
    void compressIfNeeded_preservesRuntimeSystemWithoutPersistingItAsChatHistory() {
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：compressed", 100, 20));
        SystemMessage policy = SystemMessage.from("main system policy");
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(policy);
        messages.addAll(longUsers("u1", "u2", "u3", "u4"));

        List<ChatMessage> result = compressor.compressIfNeeded(416L, "qwen3-max-2026-01-23", messages);

        assertEquals(policy, result.get(0));
        assertTrue(ChatMemoryCompressor.isCompactionContextMessage(result.get(1)));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass((Class) List.class);
        verify(aiMessageService).replaceConversationMessages(eq(416L), captor.capture());
        assertTrue(captor.getValue().stream().noneMatch(message -> message.equals(policy)));
    }

    @Test
    void compressIfNeeded_storesEstimatedCountsAndSeparateCompressionUsage() {
        Long conversationId = 415L;
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：compressed", 4821, 1350));
        List<ChatMessage> messages = longUsers("u1", "u2", "u3", "u4");

        List<ChatMessage> compressed = compressor.compressIfNeeded(
                conversationId, "qwen3-max-2026-01-23", messages);

        Map<String, Object> metadata = compressor.consumeDoneMetadata(conversationId);
        assertEquals(Boolean.TRUE, metadata.get("memoryCompressed"));
        assertEquals(tokenEstimator.estimateMessages(messages), metadata.get("tokenCountBefore"));
        assertEquals(tokenEstimator.estimateMessages(compressed), metadata.get("tokenCountAfter"));
        assertEquals(3, metadata.get("compressedMessageCount"));
        assertEquals(1, metadata.get("keptRecentCount"));
        assertEquals(1350, metadata.get("compressionOutputTokens"));
        assertEquals(4821, metadata.get("compressionTotalTokens"));
        assertTrue(compressor.consumeDoneMetadata(conversationId).isEmpty());
        verify(eventPublisher).publishEvent(any());
    }

    @Test
    void compressNow_replacesConversationMessagesAndReturnsEstimatedStats() {
        Long conversationId = 512L;
        when(aiConversationService.getByIdForCurrentUser(conversationId)).thenReturn(AiConversation.builder()
                .id(conversationId).tokenCount(6400).build());
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：compressed", 2100, 700));
        List<ChatMessage> messages = longUsers("u1", "u2", "u3", "u4");
        when(aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId)).thenReturn(
                messages.stream().map(message -> stored(conversationId, message)).toList());

        CompressionDoneMetadata result = compressor.compressNow(conversationId, "qwen3.6-plus");

        assertTrue(result.memoryCompressed());
        assertEquals(tokenEstimator.estimateMessages(messages), result.tokenCountBefore());
        assertNotEquals(700, result.tokenCountAfter());
        assertEquals(3, result.compressedMessageCount());
        assertEquals(1, result.keptRecentCount());
        assertEquals("## Current handoff\n- 任务：compressed", result.summary());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass((Class) List.class);
        verify(aiMessageService).replaceConversationMessages(eq(conversationId), captor.capture());
        verify(aiConversationService).updateTokenCount(conversationId, result.tokenCountAfter());
        assertEquals(tokenEstimator.estimateMessages(captor.getValue()), result.tokenCountAfter());
        assertEquals(2, captor.getValue().size());
        assertTrue(ChatMemoryCompressor.isCompactionContextMessage(captor.getValue().get(0)));
        assertTrue(compressor.consumeDoneMetadata(conversationId).isEmpty());
    }

    @Test
    void isCompactionContextMessage_onlyRecognizesNewSystemCompactionContext() {
        assertTrue(ChatMemoryCompressor.isCompactionContextMessage(SystemMessage.from(
                CompactionContextSupport.buildContinuationMessage("current facts", true, true))));
        assertFalse(ChatMemoryCompressor.isCompactionContextMessage(UserMessage.from("[CONVERSATION_SUMMARY]\nold facts")));
        assertFalse(ChatMemoryCompressor.isCompactionContextMessage(SystemMessage.from("Summary:\nplain system message")));
    }

    @Test
    void compressIfNeeded_sendsPreviousSummaryWithNewHistoryAndUsesOneMergedSummary() {
        Long conversationId = 816L;
        when(compressionService.compress(any(), eq("old summary"))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：latest merged goal", 1200, 600));
        ChatMessage existingContext = SystemMessage.from(CompactionContextSupport.buildContinuationMessage(
                "old summary", true, true));

        List<ChatMessage> result = compressor.compressIfNeeded(conversationId, "qwen3-max-2026-01-23", List.of(
                existingContext,
                longUser("u1"), longUser("u2"), longUser("u3")
        ));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass((Class) List.class);
        verify(compressionService).compress(captor.capture(), eq("old summary"));
        assertEquals(2, captor.getValue().size());
        assertTrue(((UserMessage) captor.getValue().get(0)).singleText().startsWith("u1"));
        assertTrue(((UserMessage) captor.getValue().get(1)).singleText().startsWith("u2"));

        String summary = CompactionContextSupport.extractExistingCompactedSummary(result.get(0));
        assertEquals("## Current handoff\n- 任务：latest merged goal", summary);
        assertFalse(summary.contains("Previously compacted context"));
        assertFalse(summary.contains("old summary\n\n"));
        assertTrue(((UserMessage) result.get(1)).singleText().startsWith("u3"));
    }

    @Test
    void compressIfNeeded_shortSessionProjectsLargeSqlToolResultBeforeBudgetDecision() {
        Long conversationId = 900L;
        StringBuilder rows = new StringBuilder("{\"columns\":[\"id\",\"payload\"],\"rowCount\":500,\"rows\":[");
        for (int i = 0; i < 500; i++) {
            if (i > 0) rows.append(',');
            rows.append("[").append(i).append(",\"").append("数据payload".repeat(20)).append("\"]");
        }
        rows.append("]}");
        List<ChatMessage> messages = List.of(
                UserMessage.from("查询大结果"),
                AiMessage.from(ToolExecutionRequest.builder().id("call-large").name("executeSelectSql").arguments("{}").build()),
                ToolExecutionResultMessage.from("call-large", "executeSelectSql", rows.toString())
        );

        List<ChatMessage> result = compressor.compressIfNeeded(conversationId, "qwen3-max-2026-01-23", messages);

        assertEquals(3, result.size());
        ToolExecutionResultMessage projected = assertInstanceOf(ToolExecutionResultMessage.class, result.get(2));
        assertEquals("call-large", projected.id());
        assertEquals("executeSelectSql", projected.toolName());
        assertTrue(projected.text().contains("\"truncated\":true"));
        assertTrue(projected.text().contains("\"rowCount\":500"));
        assertTrue(projected.text().length() < rows.length());
        verifyNoInteractions(compressionService);
        verify(aiConversationService, never()).updateTokenCount(any(), any());
    }

    @Test
    void compressIfNeeded_persistsRawKeptToolResultWhileModelViewUsesProjection() {
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：compressed", 100, 20));
        String rawResult = "x".repeat(20_000);
        List<ChatMessage> messages = List.of(
                longUser("old-1"),
                longUser("old-2"),
                AiMessage.builder().toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                        .id("call-1").name("executeSelectSql").arguments("{}").build())).build(),
                ToolExecutionResultMessage.builder()
                        .id("call-1").toolName("executeSelectSql").text(rawResult).build());

        List<ChatMessage> result = compressor.compressIfNeeded(915L, "qwen3-max-2026-01-23", messages);

        ToolExecutionResultMessage modelResult = (ToolExecutionResultMessage) result.get(result.size() - 1);
        assertTrue(modelResult.text().length() < rawResult.length());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass((Class) List.class);
        verify(aiMessageService).replaceConversationMessages(eq(915L), captor.capture());
        ToolExecutionResultMessage persisted = (ToolExecutionResultMessage) captor.getValue()
                .get(captor.getValue().size() - 1);
        assertEquals(rawResult, persisted.text());
    }

    @Test
    void compressIfNeeded_fiveSuccessiveCompressionsAlwaysMergeIntoOneCurrentSummary() {
        Long conversationId = 901L;
        AtomicInteger calls = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> latestSummary = new java.util.concurrent.atomic.AtomicReference<>();
        when(compressionService.compress(any(), nullable(String.class))).thenAnswer(invocation -> {
            int call = calls.incrementAndGet();
            String previous = invocation.getArgument(1);
            if (call > 1) assertEquals(latestSummary.get(), previous);
            String merged = "## Current handoff\n- 任务：goal-" + call
                    + "\n- 范围：schema-final\n- 可复用 SQL：SELECT order_id FROM orders WHERE id = 42"
                    + "\n- 阻塞：等待最终确认\n- 下一步：继续未完成事项";
            latestSummary.set(merged);
            return new CompressionResult(merged, 100 + call, 10);
        });

        List<ChatMessage> current = longUsers("initial-1", "initial-2", "initial-3", "initial-4");
        for (int iteration = 1; iteration <= 5; iteration++) {
            current = compressor.compressIfNeeded(conversationId, "qwen3-max-2026-01-23", current);
            assertTrue(ChatMemoryCompressor.isCompactionContextMessage(current.get(0)));
            assertEquals(latestSummary.get(), CompactionContextSupport.extractExistingCompactedSummary(current.get(0)));
            if (iteration < 5) {
                List<ChatMessage> appended = new ArrayList<>(current);
                appended.addAll(longUsers("next-" + iteration + "-1", "next-" + iteration + "-2", "next-" + iteration + "-3"));
                current = appended;
            }
        }

        assertEquals(5, calls.get());
        String finalSummary = CompactionContextSupport.extractExistingCompactedSummary(current.get(0));
        assertTrue(finalSummary.contains("任务：goal-5"));
        assertTrue(finalSummary.contains("范围：schema-final"));
        assertTrue(finalSummary.contains("SELECT order_id FROM orders WHERE id = 42"));
        assertTrue(finalSummary.contains("阻塞：等待最终确认"));
        assertTrue(finalSummary.contains("下一步：继续未完成事项"));
        assertEquals(1, finalSummary.split("## Current handoff", -1).length - 1);
        assertEquals(2, current.size());
    }

    @Test
    void compressNow_withTooFewMessagesUnderHardLimitDoesNotCreateSummary() {
        Long conversationId = 613L;
        when(aiConversationService.getByIdForCurrentUser(conversationId)).thenReturn(AiConversation.builder()
                .id(conversationId).tokenCount(900).build());
        List<ChatMessage> messages = longUsers("u1", "u2", "u3");
        when(aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId)).thenReturn(
                messages.stream().map(message -> stored(conversationId, message)).toList());

        CompressionDoneMetadata result = compressor.compressNow(conversationId, "qwen3.6-plus");

        assertFalse(result.memoryCompressed());
        assertEquals(tokenEstimator.estimateMessages(messages), result.tokenCountBefore());
        assertEquals(result.tokenCountBefore(), result.tokenCountAfter());
        assertNull(result.summary());
        verify(aiMessageService, never()).replaceConversationMessages(any(), any());
    }

    @Test
    void compressNow_emptySummaryKeepsPreviousView() {
        Long conversationId = 714L;
        when(aiConversationService.getByIdForCurrentUser(conversationId)).thenReturn(AiConversation.builder()
                .id(conversationId).tokenCount(4200).build());
        List<ChatMessage> messages = longUsers("u1", "u2", "u3", "u4");
        when(aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId)).thenReturn(
                messages.stream().map(message -> stored(conversationId, message)).toList());
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult("  ", 10, 1));

        CompressionDoneMetadata result = compressor.compressNow(conversationId, "qwen3.6-plus");

        assertFalse(result.memoryCompressed());
        assertNull(result.summary());
        verify(aiMessageService, never()).replaceConversationMessages(any(), any());
        verify(aiConversationService, never()).updateTokenCount(any(), any());
    }

    @Test
    void compressIfNeeded_cancelAfterSummaryDoesNotCommitOrReportSuccess() {
        Long conversationId = 715L;
        when(compressionService.compress(any(), nullable(String.class))).thenAnswer(invocation -> {
            run.cancel();
            return new CompressionResult("cancelled summary", 10, 1);
        });

        ModelIntegrationException error = assertThrows(ModelIntegrationException.class, () -> compressor.compressIfNeeded(
                conversationId, "qwen3-max-2026-01-23", longUsers("u1", "u2", "u3", "u4")));

        assertEquals("AGENT_RUN_CANCELLED", error.getReason());
        verify(aiConversationService, never()).updateTokenCount(any(), any());
        assertTrue(compressor.consumeDoneMetadata(conversationId).isEmpty());
    }

    @Test
    void compressIfNeeded_summaryFailureAboveHardLimitThrowsContextError() {
        Long conversationId = 716L;
        when(compressionService.compress(any(), nullable(String.class))).thenThrow(new IllegalStateException("boom"));
        List<ChatMessage> messages = List.of(
                UserMessage.from("旧消息".repeat(2000)), UserMessage.from("旧消息".repeat(2000)),
                UserMessage.from("旧消息".repeat(2000)), UserMessage.from("最新用户要求".repeat(2000))
        );

        ModelIntegrationException error = assertThrows(ModelIntegrationException.class, () -> compressor.compressIfNeeded(
                conversationId, "qwen3-max-2026-01-23", messages));

        assertEquals("CONTEXT_WINDOW_EXCEEDED", error.getReason());
        verify(aiConversationService, never()).updateTokenCount(any(), any());
    }

    @Test
    void compressNow_summaryWithoutActualReductionKeepsPreviousView() {
        Long conversationId = 717L;
        when(aiConversationService.getByIdForCurrentUser(conversationId)).thenReturn(AiConversation.builder()
                .id(conversationId).tokenCount(4200).build());
        List<ChatMessage> messages = longUsers("u1", "u2", "u3", "u4");
        when(aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId)).thenReturn(
                messages.stream().map(message -> stored(conversationId, message)).toList());
        when(compressionService.compress(any(), nullable(String.class)))
                .thenReturn(new CompressionResult("未缩减".repeat(2_000), 20, 10));

        CompressionDoneMetadata result = compressor.compressNow(conversationId, "qwen3.6-plus");

        assertFalse(result.memoryCompressed());
        assertEquals(result.tokenCountBefore(), result.tokenCountAfter());
        assertNull(result.summary());
        verify(aiMessageService, never()).replaceConversationMessages(any(), any());
        verify(aiConversationService, never()).updateTokenCount(any(), any());
    }

    @Test
    void compressNow_persistsRawKeptToolResultWhileModelViewUsesProjection() {
        Long conversationId = 918L;
        when(aiConversationService.getByIdForCurrentUser(conversationId)).thenReturn(AiConversation.builder()
                .id(conversationId).tokenCount(6400).build());
        when(compressionService.compress(any(), nullable(String.class))).thenReturn(new CompressionResult(
                "## Current handoff\n- 任务：compressed", 100, 20));
        String rawResult = "x".repeat(20_000);
        List<ChatMessage> messages = List.of(
                longUser("old-1"),
                longUser("old-2"),
                AiMessage.builder().toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                        .id("call-1").name("executeSelectSql").arguments("{}").build())).build(),
                ToolExecutionResultMessage.builder()
                        .id("call-1").toolName("executeSelectSql").text(rawResult).build());
        when(aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId)).thenReturn(
                messages.stream().map(message -> stored(conversationId, message)).toList());

        CompressionDoneMetadata result = compressor.compressNow(conversationId, "qwen3.6-plus");

        assertTrue(result.memoryCompressed());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass((Class) List.class);
        verify(aiMessageService).replaceConversationMessages(eq(conversationId), captor.capture());
        ToolExecutionResultMessage persisted = (ToolExecutionResultMessage) captor.getValue()
                .get(captor.getValue().size() - 1);
        assertEquals(rawResult, persisted.text());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void compressNow_cancelAfterSummaryDoesNotCommitOrReportSuccess() {
        Long conversationId = 919L;
        when(aiConversationService.getByIdForCurrentUser(conversationId)).thenReturn(AiConversation.builder()
                .id(conversationId).tokenCount(4200).build());
        List<ChatMessage> messages = longUsers("u1", "u2", "u3", "u4");
        when(aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId)).thenReturn(
                messages.stream().map(message -> stored(conversationId, message)).toList());
        when(compressionService.compress(any(), nullable(String.class))).thenAnswer(invocation -> {
            run.cancel();
            return new CompressionResult("cancelled summary", 10, 1);
        });

        ModelIntegrationException error = assertThrows(ModelIntegrationException.class,
                () -> compressor.compressNow(conversationId, "qwen3.6-plus"));

        assertEquals("AGENT_RUN_CANCELLED", error.getReason());
        verify(aiMessageService, never()).replaceConversationMessages(any(), any());
        verify(aiConversationService, never()).updateTokenCount(any(), any());
        verifyNoInteractions(eventPublisher);
        assertTrue(compressor.consumeDoneMetadata(conversationId).isEmpty());
    }

    private List<ChatMessage> longUsers(String... ids) {
        return java.util.Arrays.stream(ids).map(this::longUser).map(ChatMessage.class::cast).toList();
    }

    private UserMessage longUser(String id) {
        return UserMessage.from(id + "：查询订单并保留准确条件。" + "订单上下文".repeat(120));
    }

    private StoredChatMessage stored(Long conversationId, ChatMessage message) {
        return StoredChatMessage.builder()
                .conversationId(conversationId)
                .status(edu.zsc.ai.common.enums.ai.MessageStatusEnum.NORMAL.getCode())
                .data(ChatMessageSerializer.messageToJson(message))
                .build();
    }
}
