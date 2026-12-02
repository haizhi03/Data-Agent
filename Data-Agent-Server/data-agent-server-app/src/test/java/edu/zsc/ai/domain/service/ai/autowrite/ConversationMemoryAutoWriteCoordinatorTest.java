package edu.zsc.ai.domain.service.ai.autowrite;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import edu.zsc.ai.context.*;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.entity.ai.*;
import edu.zsc.ai.domain.service.ai.*;
import edu.zsc.ai.domain.service.ai.model.MemoryWriteContext;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConversationMemoryAutoWriteCoordinatorTest {
    @Mock AiMessageService aiMessageService;
    @Mock MemoryService memoryService;
    @Mock ConversationMemoryWriter memoryWriter;
    @Mock AiConversationMemoryCursorService cursorService;
    @Mock AiConversationService aiConversationService;
    @Mock ConversationMemoryAdvisoryLockService advisoryLockService;
    @InjectMocks ConversationMemoryAutoWriteCoordinator coordinator;
    final AtomicReference<List<StoredChatMessage>> source = new AtomicReference<>(List.of());
    final List<MemoryWriteContext> batches = new CopyOnWriteArrayList<>();
    AiConversationMemoryCursor cursor;

    @BeforeEach void setUp() {
        cursor = AiConversationMemoryCursor.builder().id(9L).userId(7L).conversationId(88L).build();
        RequestContext.set(RequestContextInfo.builder().userId(7L).conversationId(88L).build());
        lenient().when(aiConversationService.getById(88L)).thenReturn(AiConversation.builder().id(88L).userId(7L).build());
        lenient().when(cursorService.getOne(any(), eq(false))).thenReturn(cursor);
        lenient().when(advisoryLockService.tryRunWithConversationLock(eq(88L), any())).thenAnswer(call -> {
            call.getArgument(1, Runnable.class).run(); return true;
        });
        lenient().when(aiMessageService.getActiveMessagesForAutoWrite(88L)).thenAnswer(call -> source.get());
        lenient().when(aiMessageService.getMessagesForAutoWriteAfter(eq(88L), anyLong())).thenAnswer(call -> {
            long after = call.getArgument(1); return source.get().stream().filter(m -> m.getId() > after).toList();
        });
        lenient().doAnswer(call -> { batches.add(call.getArgument(0)); return null; })
                .when(memoryWriter).writeMemory(any(), eq(88L), eq(7L));
    }
    @AfterEach void clear() { RequestContext.clear(); AgentRequestContext.clear(); }

    @Test void processesAllBacklogOldestFirstAcrossBatches() {
        List<StoredChatMessage> messages = new ArrayList<>();
        for (int i = 0; i < 40; i++) messages.addAll(turn(i * 2L + 1));
        source.set(messages);
        coordinator.submit(88L);
        assertEquals(List.of(30, 30, 20), batches.stream().map(c -> c.newMessages().size()).toList());
        assertEquals(messages, batches.stream().flatMap(c -> c.newMessages().stream()).toList());
        assertEquals(80L, cursor.getLastProcessedMessageId());
        assertEquals(30L, batches.get(1).batchCommit().expectedCursorMessageId());
        assertEquals(80L, batches.get(0).batchCommit().observedTailMessageId());
        verify(cursorService, never()).updateById(any(AiConversationMemoryCursor.class));
    }

    @Test void keepsAnOversizedToolTurnTogether() {
        List<StoredChatMessage> messages = new ArrayList<>();
        messages.add(message(1, UserMessage.from("只统计已支付订单")));
        List<ToolExecutionRequest> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) calls.add(ToolExecutionRequest.builder().id("call-" + i).name("query").arguments("{}").build());
        messages.add(message(2, AiMessage.from(calls)));
        for (int i = 0; i < 40; i++) messages.add(message(i + 3, ToolExecutionResultMessage.from("call-" + i, "query", "{\"success\":true,\"count\":1}")));
        messages.add(message(43, AiMessage.from("完成")));
        messages.addAll(turn(44));
        source.set(messages);
        coordinator.submit(88L);
        assertEquals(List.of(43, 2), batches.stream().map(c -> c.newMessages().size()).toList());
        assertEquals(messages, batches.stream().flatMap(c -> c.newMessages().stream()).toList());
    }

    @Test void neverAdvancesAcrossAnIncompleteToolChain() {
        source.set(List.of(message(1, UserMessage.from("查询")), message(2, AiMessage.from(
                ToolExecutionRequest.builder().id("pending").name("query").arguments("{}").build()))));
        coordinator.submit(88L);
        assertTrue(batches.isEmpty());
        assertNull(cursor.getLastProcessedMessageId());
    }

    @Test void leavesAnUnfinishedUserTurnForTheNextCompletion() {
        var messages = new ArrayList<>(turn(1));
        messages.add(message(3, UserMessage.from("继续")));
        source.set(messages);
        coordinator.submit(88L);
        assertEquals(2L, cursor.getLastProcessedMessageId());
        assertEquals(1, batches.size());
    }

    @Test void existingManualMemoryDoesNotSkipEvidence() {
        source.set(turn(1));
        var version = LocalDateTime.of(2026, 11, 13, 10, 0);
        when(memoryService.getConversationWorkingMemory(7L, 88L))
                .thenReturn(AiMemory.builder().sourceType("MANUAL").updatedAt(version).build());
        coordinator.submit(88L);
        assertEquals(turn(1).stream().map(StoredChatMessage::getId).toList(),
                batches.get(0).newMessages().stream().map(StoredChatMessage::getId).toList());
        assertEquals(version, batches.get(0).workingMemorySnapshotVersion());
        verify(memoryService, never()).hasManualWritesSince(any(), any(), any());
    }

    @Test void failedSecondBatchRetainsFirstCommitAndRetriesTheSameEvidence() {
        List<StoredChatMessage> messages = new ArrayList<>();
        for (int i = 0; i < 20; i++) messages.addAll(turn(i * 2L + 1));
        source.set(messages);
        doAnswer(call -> {
            var context = call.getArgument(0, MemoryWriteContext.class);
            if (context.processedUpTo() > 30) throw BusinessException.badRequest("manual edit during generation");
            batches.add(context); return null;
        }).when(memoryWriter).writeMemory(any(), eq(88L), eq(7L));
        coordinator.submit(88L);
        assertEquals(30L, cursor.getLastProcessedMessageId());
        doAnswer(call -> { batches.add(call.getArgument(0)); return null; })
                .when(memoryWriter).writeMemory(any(), eq(88L), eq(7L));
        coordinator.submit(88L); coordinator.submit(88L);
        assertEquals(40L, cursor.getLastProcessedMessageId());
        assertEquals(31L, batches.get(1).newMessages().get(0).getId());
    }

    @Test void repeatedFailuresNeverAdvanceCursor() {
        source.set(turn(1));
        doThrow(new IllegalStateException("invalid JSON")).when(memoryWriter).writeMemory(any(), eq(88L), eq(7L));
        for (int i = 0; i < 11; i++) coordinator.submit(88L);
        verify(memoryWriter, times(6)).writeMemory(any(), eq(88L), eq(7L));
        assertNull(cursor.getLastProcessedMessageId());
    }

    @Test void emptyBacklogDoesNotGenerateMemory() {
        coordinator.submit(88L);
        assertTrue(batches.isEmpty());
        assertNull(cursor.getLastProcessedMessageId());
    }

    @Test void throttlesNextCompletionAndRunsTheFollowingOne() {
        source.set(turn(1)); coordinator.submit(88L);
        source.set(List.of(message(3, UserMessage.from("继续")), message(4, AiMessage.from("完成"))));
        coordinator.submit(88L); assertEquals(1, batches.size());
        coordinator.submit(88L); assertEquals(2, batches.size());
    }

    @Test void pendingCompletionUsesItsOwnModelSnapshot() throws Exception {
        source.set(turn(1));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var first = new edu.zsc.ai.config.ai.model.ModelRunSnapshot(Map.of(), 64);
        var next = new edu.zsc.ai.config.ai.model.ModelRunSnapshot(Map.of(), 64);
        doAnswer(call -> {
            if (batches.isEmpty()) {
                assertSame(first, AgentRequestContext.snapshot().getModelRunSnapshot());
                entered.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS));
            } else assertSame(next, AgentRequestContext.snapshot().getModelRunSnapshot());
            batches.add(call.getArgument(0)); return null;
        }).when(memoryWriter).writeMemory(any(), eq(88L), eq(7L));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var work = executor.submit(() -> {
                RequestContext.set(RequestContextInfo.builder().userId(7L).conversationId(88L).build());
                AgentRequestContext.set(AgentRequestContextInfo.builder().modelRunSnapshot(first).build());
                try { coordinator.submit(88L); } finally { RequestContext.clear(); AgentRequestContext.clear(); }
            });
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            source.set(List.of(message(1, UserMessage.from("口径")), message(2, AiMessage.from("完成")),
                    message(3, UserMessage.from("继续")), message(4, AiMessage.from("完成"))));
            coordinator.submit(88L);
            AgentRequestContext.set(AgentRequestContextInfo.builder().modelRunSnapshot(next).build());
            coordinator.submit(88L);
            release.countDown(); work.get(3, TimeUnit.SECONDS);
            assertEquals(2, batches.size());
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    private List<StoredChatMessage> turn(long id) {
        return List.of(message(id, UserMessage.from("确认口径 " + id)), message(id + 1, AiMessage.from("完成")));
    }
    private StoredChatMessage message(long id, ChatMessage message) {
        return StoredChatMessage.builder().id(id).conversationId(88L).role(message.type().name())
                .data(StoredChatMessageCodec.serialize(message)).createdAt(LocalDateTime.of(2026, 11, 13, 10, 0)).build();
    }
}
