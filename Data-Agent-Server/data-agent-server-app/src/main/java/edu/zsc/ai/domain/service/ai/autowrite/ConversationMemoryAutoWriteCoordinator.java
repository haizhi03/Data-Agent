package edu.zsc.ai.domain.service.ai.autowrite;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import edu.zsc.ai.domain.model.entity.ai.AiConversation;
import edu.zsc.ai.domain.model.entity.ai.AiConversationMemoryCursor;
import edu.zsc.ai.domain.model.entity.ai.AiMemory;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.service.ai.AiConversationMemoryCursorService;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.service.ai.AiMessageService;
import edu.zsc.ai.domain.service.ai.MemoryService;
import edu.zsc.ai.domain.service.ai.model.MemoryWriteContext;
import edu.zsc.ai.context.RequestContext;
import edu.zsc.ai.context.RequestContextInfo;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.context.ModelContextScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Coordinates per-conversation auto memory writes with serialization
 * (at most one in-flight + one pending per conversation).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConversationMemoryAutoWriteCoordinator {

    private static final int MAX_MESSAGES_PER_EXTRACTION = 30;
    /**
     * Number of completed chat turns to skip between two extractions. Counter is initialized to this value
     * so the first {@link #submit} after a cold start runs immediately; each subsequent run resets the
     * counter to 0, meaning one throttled submit per extraction (interval=1 → every other completion).
     */
    private static final int EXTRACTION_INTERVAL = 1;

    private final AiMessageService aiMessageService;
    private final MemoryService memoryService;
    private final ConversationMemoryWriter memoryWriter;
    private final AiConversationMemoryCursorService cursorService;
    private final AiConversationService aiConversationService;
    private final ConversationMemoryAdvisoryLockService advisoryLockService;

    private final ConcurrentHashMap<Long, AtomicBoolean> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, PendingContext> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, AtomicInteger> turnCounters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, AtomicInteger> failureCounts = new ConcurrentHashMap<>();

    public void submit(Long conversationId) {
        // Throttle: execute on first call, then skip EXTRACTION_INTERVAL turns before next extraction.
        // Counter tracks turns since last extraction (or init). Starts at EXTRACTION_INTERVAL so first call passes.
        AtomicInteger turnsSince = turnCounters.computeIfAbsent(conversationId, k -> new AtomicInteger(EXTRACTION_INTERVAL));
        if (turnsSince.incrementAndGet() <= EXTRACTION_INTERVAL) {
            log.info("[MemAutoWrite] Throttled: conversationId={}, turn={}/{}", conversationId, turnsSince.get(), EXTRACTION_INTERVAL);
            return;
        }
        turnsSince.set(0);
        log.info("[MemAutoWrite] Throttle passed, starting extraction: conversationId={}", conversationId);

        executeWithPendingCheck(conversationId);
    }

    private void executeWithPendingCheck(Long conversationId) {
        AtomicBoolean running = inFlight.computeIfAbsent(conversationId, k -> new AtomicBoolean(false));
        PendingContext next = new PendingContext(RequestContext.snapshot(), AgentRequestContext.snapshot());
        synchronized (running) {
            if (running.get()) {
                pending.put(conversationId, next);
                log.info("[MemAutoWrite] Already in-flight, marked pending: conversationId={}", conversationId);
                return;
            }
            running.set(true);
        }
        boolean released = false;
        try {
            while (true) {
                try (var ignored = new ModelContextScope(next.request(), next.agent())) {
                    boolean ran = advisoryLockService.tryRunWithConversationLock(conversationId, () -> doWrite(conversationId));
                    if (!ran) log.info("[MemAutoWrite] Extraction skipped (advisory lock not acquired): conversationId={}", conversationId);
                }
                synchronized (running) {
                    next = pending.remove(conversationId);
                    if (next == null) {
                        running.set(false);
                        released = true;
                        return;
                    }
                }
                log.info("[MemAutoWrite] Running pending follow-up: conversationId={}", conversationId);
            }
        } finally {
            if (!released) synchronized (running) { running.set(false); }
        }
    }

    private record PendingContext(RequestContextInfo request, AgentRequestContextInfo agent) {}

    private void doWrite(Long conversationId) {
        long startTime = System.currentTimeMillis();
        try {
            log.info("[MemAutoWrite] --- doWrite START --- conversationId={}", conversationId);

            AiConversation conversation = aiConversationService.getById(conversationId);
            if (conversation == null) {
                log.warn("[MemAutoWrite] Conversation not found, skipping: conversationId={}", conversationId);
                return;
            }
            Long userId = conversation.getUserId();
            log.info("[MemAutoWrite] Loaded conversation: conversationId={}, userId={}", conversationId, userId);

            AiConversationMemoryCursor cursor = getOrCreateCursor(conversationId, userId);
            log.info("[MemAutoWrite] Cursor state: conversationId={}, lastProcessedMessageId={}, lastProcessedAt={}",
                    conversationId, cursor.getLastProcessedMessageId(), cursor.getLastProcessedAt());

            List<StoredChatMessage> remaining = fetchNewMessages(conversationId, cursor);
            while (true) {
                List<StoredChatMessage> batch = ConversationMemoryBatchSelector.select(remaining, MAX_MESSAGES_PER_EXTRACTION);
                if (batch.isEmpty()) {
                    log.info("[MemAutoWrite] No closed evidence prefix; cursor retained: conversationId={} remaining={}", conversationId, remaining.size());
                    return;
                }
                var startedAt = LocalDateTime.now();
                AiMemory working = memoryService.getConversationWorkingMemory(userId, conversationId);
                Long processedUpTo = batch.get(batch.size() - 1).getId();
                var commit = new edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit(cursor.getId(),
                        cursor.getLastProcessedMessageId(), processedUpTo,
                        remaining.get(remaining.size() - 1).getId(),
                        edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit.hash(batch), startedAt);
                MemoryWriteContext context = new MemoryWriteContext(batch, List.of(), false, 0, processedUpTo,
                        working == null ? null : working.getUpdatedAt(), commit);
                log.info("[MemAutoWrite] batch conversationId={} from={} to={} count={} backlog={}",
                        conversationId, batch.get(0).getId(), processedUpTo, batch.size(), remaining.size());
                // Writer commits memory and cursor together. A manual edit never advances this cursor.
                memoryWriter.writeMemory(context, conversationId, userId);
                cursor.setLastProcessedMessageId(processedUpTo); // local snapshot only, after successful commit
                resetFailureCount(conversationId);
                if (batch.size() == remaining.size()) break;
                remaining = remaining.subList(batch.size(), remaining.size()); // drain the captured backlog without rereading it
            }
            log.info("[MemAutoWrite] --- doWrite SUCCESS --- conversationId={}, totalElapsedMs={}",
                    conversationId, System.currentTimeMillis() - startTime);
        } catch (Exception e) {
            long totalElapsed = System.currentTimeMillis() - startTime;
            log.error("[MemAutoWrite] --- doWrite FAILED --- conversationId={}, totalElapsedMs={}", conversationId, totalElapsed, e);
            handleFailure(conversationId);
        }
    }

    private List<StoredChatMessage> fetchNewMessages(Long conversationId, AiConversationMemoryCursor cursor) {
        if (cursor.getLastProcessedMessageId() != null) {
            return aiMessageService.getMessagesForAutoWriteAfter(
                    conversationId, cursor.getLastProcessedMessageId());
        }
        return aiMessageService.getActiveMessagesForAutoWrite(conversationId);
    }

    private AiConversationMemoryCursor getOrCreateCursor(Long conversationId, Long userId) {
        LambdaQueryWrapper<AiConversationMemoryCursor> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(AiConversationMemoryCursor::getConversationId, conversationId);
        AiConversationMemoryCursor cursor = cursorService.getOne(wrapper, false);

        if (cursor == null) {
            cursor = AiConversationMemoryCursor.builder()
                    .userId(userId)
                    .conversationId(conversationId)
                    .createdAt(LocalDateTime.now())
                    .updatedAt(LocalDateTime.now())
                    .build();
            cursorService.save(cursor);
        }
        return cursor;
    }

    private void resetFailureCount(Long conversationId) {
        AtomicInteger count = failureCounts.get(conversationId);
        if (count != null) {
            count.set(0);
        }
    }

    private void handleFailure(Long conversationId) {
        AtomicInteger count = failureCounts.computeIfAbsent(conversationId, k -> new AtomicInteger(0));
        int failures = count.incrementAndGet();
        // Failed generation must not mark unseen evidence as processed. A later completion
        // can retry the retained slice; foreground chat is independent of this worker.
        log.warn("[MemAutoWrite] extraction_failure conversationId={} consecutiveFailures={} cursorRetained=true",
                conversationId, failures);
    }
}
