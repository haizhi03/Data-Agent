package edu.zsc.ai.domain.service.ai.recall;

import java.util.List;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import edu.zsc.ai.common.constant.MemoryRecallLogConstant;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
public class MemoryRecallManager {

    private static final Logger runtimeLog = LoggerFactory.getLogger(MemoryRecallLogConstant.LOGGER_NAME);

    private final MemoryRecallQueryPlanner queryPlanner;
    private final MemoryRecallHandlerChain handlerChain;
    private final MemoryRecallPostProcessor postProcessor;
    private final edu.zsc.ai.config.ai.MemoryProperties memoryProperties;
    private final java.util.concurrent.Executor recallExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public MemoryRecallManager(MemoryRecallQueryPlanner queryPlanner, MemoryRecallHandlerChain handlerChain,
                               MemoryRecallPostProcessor postProcessor, edu.zsc.ai.config.ai.MemoryProperties memoryProperties,
                               @org.springframework.beans.factory.annotation.Qualifier("memoryRecallExecutor") java.util.concurrent.Executor recallExecutor) {
        this.queryPlanner = queryPlanner;
        this.handlerChain = handlerChain;
        this.postProcessor = postProcessor;
        this.memoryProperties = memoryProperties;
        this.recallExecutor = recallExecutor;
    }

    public MemoryRecallManager(MemoryRecallQueryPlanner planner, MemoryRecallHandlerChain handlers, MemoryRecallPostProcessor processor) {
        this(planner, handlers, processor, new edu.zsc.ai.config.ai.MemoryProperties(), Runnable::run);
    }

    public MemoryRecallResult recall(MemoryRecallContext input) {
        if (input == null) {
            return MemoryRecallResult.empty();
        }

        MemoryRecallContext context = normalize(input);
        recordRecallStart(context);
        List<MemoryRecallQuery> queries = queryPlanner.plan(context);
        recordPlannedQueries(context, queries);
        if (log.isDebugEnabled()) {
            log.debug("Memory recall planned queries: conversationId={}, recallMode={}, queries={}",
                    context.getConversationId(),
                    context.getRecallMode(),
                    summarizeQueries(queries));
        }
        List<MemoryRecallItem> merged = executeQueries(queries);
        recordPrePostProcess(context, merged);

        MemoryRecallResult result = postProcessor.process(context, merged);
        recordRecallComplete(context, result);
        return result;
    }

    private List<MemoryRecallItem> executeQueries(List<MemoryRecallQuery> queries) {
        long started = System.nanoTime();
        List<MemoryRecallItem> result = new java.util.ArrayList<>();
        // Cheap deterministic preferences remain available even when semantic retrieval times out.
        queries.stream().filter(q -> q.queryStrategy() == MemoryRecallQueryStrategy.BROWSE)
                .forEach(q -> { recordQueryDispatch(q); result.addAll(handlerChain.handle(q)); });
        var semantic = queries.stream().filter(q -> q.queryStrategy() != MemoryRecallQueryStrategy.BROWSE).toList();
        if (semantic.isEmpty()) return result;
        long timeout = Math.max(1, memoryProperties.getRetrieval().getTimeoutMillis());
        var partial = new java.util.concurrent.ConcurrentLinkedQueue<MemoryRecallItem>();
        var request = edu.zsc.ai.context.RequestContext.snapshot();
        var agent = edu.zsc.ai.context.AgentRequestContext.snapshot();
        java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(() -> {
            try (var context = new edu.zsc.ai.context.ModelContextScope(request, agent);
                 var execution = MemoryRecallExecution.open(timeout)) {
                for (var query : semantic) {
                    if (Thread.currentThread().isInterrupted()) break;
                    recordQueryDispatch(query);
                    partial.addAll(handlerChain.handle(query));
                }
            }
            return null;
        });
        boolean timedOut = false;
        try {
            recallExecutor.execute(task);
            task.get(timeout, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException error) {
            timedOut = true;
            task.cancel(true);
        } catch (InterruptedException error) {
            task.cancel(true);
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.RejectedExecutionException error) {
            task.cancel(true);
            log.warn("Memory semantic recall unavailable; using deterministic preferences", error);
        }
        result.addAll(partial);
        log.info("[ContextLatency] memoryRecall elapsedMs={} timeoutMs={} timedOut={} count={}",
                (System.nanoTime() - started) / 1_000_000, timeout, timedOut, result.size());
        return result;
    }

    private MemoryRecallContext normalize(MemoryRecallContext input) {
        return input.toBuilder()
                .scope(normalizeToken(input.getScope()))
                .memoryType(normalizeToken(input.getMemoryType()))
                .subType(normalizeToken(input.getSubType()))
                .build();
    }

    private String normalizeToken(String value) {
        return StringUtils.isBlank(value) ? null : value.trim().toUpperCase();
    }

    private void recordRecallStart(MemoryRecallContext context) {
        runtimeLog.info("{} recallMode={} queryText={} requestedScope={} requestedMemoryType={} requestedSubType={}",
                MemoryRecallLogConstant.EVENT_RECALL_START,
                context.getRecallMode() == null ? null : context.getRecallMode().name(),
                context.getQueryText(),
                context.getScope(),
                context.getMemoryType(),
                context.getSubType());
    }

    private void recordPlannedQueries(MemoryRecallContext context, List<MemoryRecallQuery> queries) {
        runtimeLog.info("{} recallMode={} plannedQueries={}",
                MemoryRecallLogConstant.EVENT_RECALL_PLANNED,
                context.getRecallMode() == null ? null : context.getRecallMode().name(),
                summarizeQueries(queries));
    }

    private void recordQueryDispatch(MemoryRecallQuery query) {
        runtimeLog.info("{} queryName={} planningReason={} targetScope={} queryStrategy={} priority={}",
                MemoryRecallLogConstant.EVENT_RECALL_QUERY_DISPATCH,
                query.queryName(),
                query.planningReason(),
                query.targetScope(),
                query.queryStrategy() == null ? null : query.queryStrategy().name(),
                query.priority());
    }

    private void recordPrePostProcess(MemoryRecallContext context, List<MemoryRecallItem> merged) {
        runtimeLog.info("{} recallMode={} mergedCount={} resultMemoryIds={}",
                MemoryRecallLogConstant.EVENT_RECALL_POST_PROCESS,
                context.getRecallMode() == null ? null : context.getRecallMode().name(),
                merged.size(),
                merged.stream().map(MemoryRecallItem::getId).toList());
    }

    private void recordRecallComplete(MemoryRecallContext context, MemoryRecallResult result) {
        runtimeLog.info("{} recallMode={} finalCount={} summary={} appliedFilters={}",
                MemoryRecallLogConstant.EVENT_RECALL_COMPLETE,
                context.getRecallMode() == null ? null : context.getRecallMode().name(),
                result.getItems() == null ? 0 : result.getItems().size(),
                result.getSummary(),
                result.getAppliedFilters());
    }

    private String summarizeQueries(List<MemoryRecallQuery> queries) {
        return queries.stream()
                .map(query -> query.queryName()
                        + "{reason=" + query.planningReason()
                        + ",scope=" + query.targetScope()
                        + ",strategy=" + query.queryStrategy()
                        + ",priority=" + query.priority()
                        + "}")
                .collect(Collectors.joining(", "));
    }
}
