package edu.zsc.ai.agent.memory;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageSerializer;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import dev.langchain4j.data.message.SystemMessage;
import edu.zsc.ai.agent.memory.context.ConservativeTokenEstimator;
import edu.zsc.ai.agent.memory.context.ContextBudget;
import edu.zsc.ai.agent.memory.context.RecentHistorySelector;
import edu.zsc.ai.agent.memory.context.ToolResultProjector;
import edu.zsc.ai.common.constant.CompressionLogConstant;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.model.ModelIntegrationException;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRunSnapshot;
import edu.zsc.ai.config.ai.model.ProtocolStateCodec;
import edu.zsc.ai.config.ai.model.ResolvedModelConfig;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.domain.event.MemoryCompressionStartedEvent;
import edu.zsc.ai.domain.model.entity.ai.AiConversation;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.service.ai.AiMessageService;
import edu.zsc.ai.domain.service.ai.CompressionService;
import edu.zsc.ai.domain.service.ai.model.CompressionDoneMetadata;
import edu.zsc.ai.domain.service.ai.model.CompressionResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ChatMemoryCompressor {

    private static final Logger runtimeLog = LoggerFactory.getLogger(CompressionLogConstant.LOGGER_NAME);
    private static final int MIN_MESSAGES_FOR_COMPRESSION = 4;
    private static final int MAX_SUMMARY_RESERVE_TOKENS = 4_096;
    private static final int MAX_CACHED_CONVERSATIONS = 100;
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);

    private final AiConversationService aiConversationService;
    private final AiMessageService aiMessageService;
    private final CompressionService compressionService;
    private final ApplicationEventPublisher eventPublisher;
    private final AiModelCatalog aiModelCatalog;
    private final ConservativeTokenEstimator tokenEstimator = new ConservativeTokenEstimator();
    private final ToolResultProjector toolResultProjector = new ToolResultProjector(tokenEstimator);
    private final RecentHistorySelector recentHistorySelector = new RecentHistorySelector(tokenEstimator);

    private final Set<Long> compressingConversations = ConcurrentHashMap.newKeySet();
    private final Cache<Long, Map<String, Object>> completedCompressionMetadata = conversationCache();

    private static <T> Cache<Long, T> conversationCache() {
        return Caffeine.newBuilder()
                .maximumSize(MAX_CACHED_CONVERSATIONS)
                .expireAfterAccess(CACHE_TTL)
                .build();
    }

    public void forgetConversation(Long conversationId) {
        if (conversationId != null) {
            completedCompressionMetadata.invalidate(conversationId);
        }
    }

    public List<ChatMessage> compressIfNeeded(Long conversationId, String modelName, List<ChatMessage> messages) {
        if (modelName == null || messages == null) {
            return messages;
        }
        List<ChatMessage> runtimeSystem = messages.stream()
                .filter(message -> message instanceof SystemMessage && !isCompactionContextMessage(message))
                .toList();
        List<ChatMessage> compressible = messages.stream()
                .filter(message -> !(message instanceof SystemMessage) || isCompactionContextMessage(message))
                .toList();
        CompressionPreparation preparation = prepareCompression(modelName, messages, compressible, runtimeSystem);
        return executeCompression(conversationId, modelName, preparation, CompressionTrigger.AUTOMATIC).messages();
    }

    public Map<String, Object> consumeDoneMetadata(Long conversationId) {
        if (conversationId == null) {
            return Map.of();
        }
        Map<String, Object> metadata = completedCompressionMetadata.getIfPresent(conversationId);
        completedCompressionMetadata.invalidate(conversationId);
        if (metadata == null || metadata.isEmpty()) {
            return Map.of();
        }
        return new LinkedHashMap<>(metadata);
    }

    public CompressionDoneMetadata compressNow(Long conversationId, String modelName) {
        if (conversationId == null || modelName == null) {
            return new CompressionDoneMetadata(false, null, null, 0, 0, null, null, null);
        }

        AiConversation conversation = aiConversationService.getByIdForCurrentUser(conversationId);
        if (conversation == null) {
            return new CompressionDoneMetadata(false, null, null, 0, 0, null, null, null);
        }
        List<StoredChatMessage> storedMessages = aiMessageService.getActiveByConversationIdOrderByCreatedAtAsc(conversationId);
        List<ChatMessage> messages = CustomChatMemoryStore.moveCompactionContextToFront(storedMessages.stream()
                .map(item -> StoredChatMessageCodec.deserialize(item.getData()))
                .toList());
        CompressionPreparation preparation = prepareCompression(modelName, messages, messages, List.of());
        return executeCompression(conversationId, modelName, preparation, CompressionTrigger.MANUAL).metadata();
    }

    private CompressionPreparation prepareCompression(String modelName,
                                                      List<ChatMessage> sourceView,
                                                      List<ChatMessage> originalMessages,
                                                      List<ChatMessage> runtimeSystem) {
        ContextBudget budget = resolveContextBudget(modelName);
        List<ChatMessage> projected = toolResultProjector.project(
                originalMessages, budget.projectionTokensPerToolResult());
        int fixedTokens = tokenEstimator.estimateMessages(runtimeSystem);
        int tokenCount = fixedTokens + tokenEstimator.estimateMessages(projected);
        CompressionCheck check = new CompressionCheck(tokenCount, resolveMemoryThreshold(modelName), budget,
                fixedTokens, runtimeSystem);
        return new CompressionPreparation(sourceView, originalMessages, projected, check);
    }

    private CompressionOutcome executeCompression(Long conversationId,
                                                  String modelName,
                                                  CompressionPreparation preparation,
                                                  CompressionTrigger trigger) {
        CompressionCheck check = preparation.check();
        List<ChatMessage> originalMessages = preparation.originalMessages();
        List<ChatMessage> projected = preparation.projectedMessages();
        boolean automatic = trigger == CompressionTrigger.AUTOMATIC;
        if ((automatic && !check.exceeded()) || originalMessages.size() < MIN_MESSAGES_FOR_COMPRESSION) {
            if (!automatic && originalMessages.size() < MIN_MESSAGES_FOR_COMPRESSION) {
                recordCompressionEvent(conversationId, CompressionLogConstant.EVENT_COMPRESSION_SKIPPED, fieldsOf(
                        CompressionLogConstant.FIELD_DECISION, CompressionLogConstant.DECISION_SKIP_NOT_ENOUGH_MESSAGES,
                        CompressionLogConstant.FIELD_MODEL_NAME, modelName,
                        CompressionLogConstant.FIELD_TOKEN_COUNT_BEFORE, check.tokenCount(),
                        CompressionLogConstant.FIELD_THRESHOLD, check.threshold(),
                        CompressionLogConstant.FIELD_MESSAGE_COUNT, originalMessages.size()
                ));
            }
            ensureWithinHardLimit(check);
            return CompressionOutcome.skipped(preparation);
        }

        if (!compressingConversations.add(conversationId)) {
            recordCompressionEvent(conversationId, CompressionLogConstant.EVENT_COMPRESSION_SKIPPED, fieldsOf(
                    CompressionLogConstant.FIELD_DECISION, CompressionLogConstant.DECISION_SKIP_ALREADY_IN_PROGRESS,
                    CompressionLogConstant.FIELD_MODEL_NAME, modelName,
                    CompressionLogConstant.FIELD_TOKEN_COUNT_BEFORE, check.tokenCount(),
                    CompressionLogConstant.FIELD_THRESHOLD, check.threshold(),
                    CompressionLogConstant.FIELD_MESSAGE_COUNT, originalMessages.size()
            ));
            ensureWithinHardLimit(check);
            return CompressionOutcome.skipped(preparation);
        }

        try {
            recordCompressionEvent(conversationId, CompressionLogConstant.EVENT_COMPRESSION_STARTED, fieldsOf(
                    CompressionLogConstant.FIELD_DECISION, CompressionLogConstant.DECISION_COMPRESS,
                    CompressionLogConstant.FIELD_MODEL_NAME, modelName,
                    CompressionLogConstant.FIELD_TOKEN_COUNT_BEFORE, check.tokenCount(),
                    CompressionLogConstant.FIELD_THRESHOLD, check.threshold(),
                    CompressionLogConstant.FIELD_MESSAGE_COUNT, originalMessages.size()
            ));
            if (automatic) {
                eventPublisher.publishEvent(new MemoryCompressionStartedEvent(this, conversationId));
            }
            ManualCompressionResult result = doCompress(
                    conversationId, modelName, check, originalMessages, projected);
            List<ChatMessage> compressedView = check.withRuntimeSystem(result.messages());
            commitCompression(conversationId, result.persistenceMessages());
            aiConversationService.updateTokenCount(conversationId, result.tokenCountAfter());
            CompressionOutcome outcome = CompressionOutcome.completed(compressedView, result);
            if (automatic) {
                rememberDoneMetadata(conversationId, outcome.metadata());
            }
            return outcome;
        } catch (Exception e) {
            recordCompressionError(conversationId, CompressionLogConstant.EVENT_COMPRESSION_FAILED, e, fieldsOf(
                    CompressionLogConstant.FIELD_MODEL_NAME, modelName,
                    CompressionLogConstant.FIELD_TOKEN_COUNT_BEFORE, check.tokenCount(),
                    CompressionLogConstant.FIELD_THRESHOLD, check.threshold(),
                    CompressionLogConstant.FIELD_MESSAGE_COUNT, originalMessages.size()
            ));
            if (isCancellation(e)) {
                throw (RuntimeException) e;
            }
            ensureWithinHardLimit(check);
            log.warn(automatic
                    ? "Compression failed for conversation {}, keeping projected messages"
                    : "Manual compression failed for conversation {}, keeping original messages", conversationId, e);
            return CompressionOutcome.skipped(preparation);
        } finally {
            compressingConversations.remove(conversationId);
        }
    }

    public static boolean isCompactionContextMessage(ChatMessage message) {
        return CompactionContextSupport.isCompactionContextMessage(message);
    }

    private void commitCompression(Long conversationId, List<ChatMessage> persistenceView) {
        ensureActive();
        aiMessageService.replaceConversationMessages(conversationId, persistenceView);
    }

    private ManualCompressionResult doCompress(Long conversationId, String modelName,
                                               CompressionCheck check,
                                               List<ChatMessage> originalMessages,
                                               List<ChatMessage> projectedMessages) {
        String existingSummary = CompactionContextSupport.extractExistingCompactedSummary(
                projectedMessages.isEmpty() ? null : projectedMessages.get(0));
        int historyBudget = check.budget().remainingHistoryTokens(check.fixedTokens());
        int summaryReserve = Math.min(MAX_SUMMARY_RESERVE_TOKENS, Math.max(64, historyBudget / 4));
        if (summaryReserve >= historyBudget) {
            summaryReserve = Math.max(0, historyBudget / 2);
        }
        RecentHistorySelector.Selection selection = recentHistorySelector.select(
                projectedMessages, historyBudget - summaryReserve, existingSummary != null);
        if (selection.splitIndex() == 0) {
            throw new IllegalStateException("No token-bounded closed history prefix is available for compression");
        }

        List<ChatMessage> compactedWindow = selection.prefix();
        List<ChatMessage> toCompress = existingSummary == null
                ? compactedWindow : compactedWindow.subList(1, compactedWindow.size());
        List<ChatMessage> toKeep = selection.suffix();
        logRuntimeInfo("compression_payload", conversationId, fieldsOf(
                "modelName", modelName,
                "splitIndex", selection.splitIndex(),
                "toCompressCount", compactedWindow.size(),
                "toKeepCount", toKeep.size(),
                "hasExistingCompactedSummary", existingSummary != null,
                "toCompressMessages", toCompress.stream().map(m -> m instanceof AiMessage ai ? ProtocolStateCodec.portable(ai) : m).map(ChatMessageSerializer::messageToJson).toList(),
                "toKeepMessages", toKeep.stream().map(m -> m instanceof AiMessage ai ? ProtocolStateCodec.portable(ai) : m).map(ChatMessageSerializer::messageToJson).toList()
        ));

        long generationStarted = System.nanoTime();
        CompressionResult compressionResult;
        try {
            compressionResult = compressionService.compress(toCompress, existingSummary);
        } finally {
            log.info("[ContextLatency] compression conversationId={} model={} generationMs={}",
                    conversationId, modelName, (System.nanoTime() - generationStarted) / 1_000_000);
        }
        ensureActive();
        if (compressionResult == null) {
            throw new IllegalStateException("Compression returned no result");
        }
        String summary = CompactionContextSupport.summaryBody(compressionResult.summary());
        if (summary.isBlank()) {
            throw new IllegalStateException("Compression returned an empty summary");
        }

        SystemMessage continuation = SystemMessage.from(CompactionContextSupport.buildContinuationMessage(
                summary, true, !toKeep.isEmpty()));
        List<ChatMessage> compressedMessages = new ArrayList<>(toKeep.size() + 1);
        compressedMessages.add(continuation);
        compressedMessages.addAll(toKeep);
        List<ChatMessage> persistenceMessages = new ArrayList<>(toKeep.size() + 1);
        persistenceMessages.add(continuation);
        persistenceMessages.addAll(originalMessages.subList(selection.splitIndex(), originalMessages.size()));
        int tokenCountAfter = check.fixedTokens() + tokenEstimator.estimateMessages(compressedMessages);
        if (tokenCountAfter >= check.tokenCount()) {
            throw new IllegalStateException("Compression did not reduce the model context");
        }
        if (tokenCountAfter > check.budget().remainingHistoryTokens(0)) {
            throw ContextBudget.contextWindowExceeded();
        }
        ensureActive();

        recordCompressionEvent(conversationId, CompressionLogConstant.EVENT_COMPRESSION_COMPLETED, fieldsOf(
                CompressionLogConstant.FIELD_DECISION, CompressionLogConstant.DECISION_COMPRESSED,
                CompressionLogConstant.FIELD_MODEL_NAME, modelName,
                CompressionLogConstant.FIELD_TOKEN_COUNT_BEFORE, check.tokenCount(),
                CompressionLogConstant.FIELD_TOKEN_COUNT_AFTER, tokenCountAfter,
                CompressionLogConstant.FIELD_THRESHOLD, check.threshold(),
                CompressionLogConstant.FIELD_MESSAGE_COUNT, projectedMessages.size(),
                CompressionLogConstant.FIELD_COMPRESSED_MESSAGE_COUNT, compactedWindow.size(),
                CompressionLogConstant.FIELD_KEPT_RECENT_COUNT, toKeep.size(),
                CompressionLogConstant.FIELD_SUMMARY_LENGTH, summary.length(),
                CompressionLogConstant.FIELD_OUTPUT_TOKENS, compressionResult.outputTokens(),
                CompressionLogConstant.FIELD_TOTAL_TOKENS, compressionResult.totalTokens()
        ));
        logRuntimeInfo("compression_summary", conversationId, fieldsOf(
                "modelName", modelName, "summary", summary,
                "outputTokens", compressionResult.outputTokens(),
                "totalTokens", compressionResult.totalTokens()
        ));
        log.info("Conversation {} compressed: estimated tokens {} -> {}, threshold={}, compressedMessages={}, keptRecent={}",
                conversationId, check.tokenCount(), tokenCountAfter, check.threshold(), compactedWindow.size(), toKeep.size());
        return new ManualCompressionResult(compressedMessages, persistenceMessages, check.tokenCount(), tokenCountAfter,
                compactedWindow.size(), toKeep.size(), summary,
                compressionResult.outputTokens(), compressionResult.totalTokens());
    }

    private int resolveMemoryThreshold(String modelName) {
        ResolvedModelConfig model = currentMainModel();
        if (model != null) {
            return model.memoryThreshold();
        }
        if (!aiModelCatalog.supports(modelName)) {
            log.warn("Unknown model '{}', falling back to default model limits", modelName);
        }
        return aiModelCatalog.resolveMemoryThreshold(modelName);
    }

    private ContextBudget resolveContextBudget(String modelName) {
        ResolvedModelConfig model = currentMainModel();
        if (model != null) {
            return ContextBudget.forModel(model);
        }
        String resolvedName = aiModelCatalog.supports(modelName) ? modelName : aiModelCatalog.defaultModelName();
        return ContextBudget.forLegacyModel(aiModelCatalog.resolve(resolvedName).getMaxContextTokens());
    }

    private ResolvedModelConfig currentMainModel() {
        AgentRequestContextInfo context = AgentRequestContext.snapshot();
        ModelRunSnapshot run = context == null ? null : context.getModelRunSnapshot();
        return run == null ? null : run.model(ModelPurpose.forMainAgent(AgentModeEnum.fromRequest(context.getAgentMode())));
    }

    private void ensureActive() {
        AgentRequestContextInfo context = AgentRequestContext.snapshot();
        ModelRunSnapshot run = context == null ? null : context.getModelRunSnapshot();
        if (run != null) {
            run.ensureActive();
        }
    }

    private void ensureWithinHardLimit(CompressionCheck check) {
        if (check.tokenCount() > check.budget().remainingHistoryTokens(0)) {
            throw ContextBudget.contextWindowExceeded();
        }
    }

    private boolean isCancellation(Exception error) {
        return error instanceof ModelIntegrationException modelError
                && "AGENT_RUN_CANCELLED".equals(modelError.getReason());
    }

    private void rememberDoneMetadata(Long conversationId, CompressionDoneMetadata metadata) {
        completedCompressionMetadata.put(conversationId, metadata.toMap());
    }

    private record CompressionPreparation(
            List<ChatMessage> sourceView,
            List<ChatMessage> originalMessages,
            List<ChatMessage> projectedMessages,
            CompressionCheck check
    ) {
    }

    private record CompressionOutcome(List<ChatMessage> messages, CompressionDoneMetadata metadata) {
        private static CompressionOutcome skipped(CompressionPreparation preparation) {
            CompressionCheck check = preparation.check();
            int tokenCount = check.tokenCount();
            return new CompressionOutcome(
                    check.withRuntimeSystem(preparation.projectedMessages()),
                    new CompressionDoneMetadata(false, tokenCount, tokenCount, 0,
                            preparation.originalMessages().size(), null, null, null)
            );
        }

        private static CompressionOutcome completed(List<ChatMessage> messages, ManualCompressionResult result) {
            return new CompressionOutcome(messages, new CompressionDoneMetadata(
                    true, result.tokenCountBefore(), result.tokenCountAfter(), result.compressedMessageCount(),
                    result.keptRecentCount(), result.summary(), result.compressionOutputTokens(),
                    result.compressionTotalTokens()));
        }
    }

    private enum CompressionTrigger {
        AUTOMATIC,
        MANUAL
    }

    private void recordCompressionEvent(Long conversationId, String eventName, Map<String, Object> payload) {
        logRuntimeInfo(eventName, conversationId, payload != null ? new LinkedHashMap<>(payload) : new LinkedHashMap<>());
    }

    private void recordCompressionError(Long conversationId, String eventName, Throwable throwable, Map<String, Object> payload) {
        runtimeLog.error("{} conversationId={} {}", eventName, conversationId,
                payload != null ? new LinkedHashMap<>(payload) : new LinkedHashMap<>(), throwable);
    }

    private void logRuntimeInfo(String eventName, Long conversationId, Map<String, Object> fields) {
        runtimeLog.info("{} conversationId={} {}", eventName, conversationId, fields);
    }

    private Map<String, Object> fieldsOf(Object... keyValues) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (keyValues == null) {
            return fields;
        }
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            fields.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return fields;
    }

    private record ManualCompressionResult(
            List<ChatMessage> messages,
            List<ChatMessage> persistenceMessages,
            Integer tokenCountBefore,
            Integer tokenCountAfter,
            int compressedMessageCount,
            int keptRecentCount,
            String summary,
            Integer compressionOutputTokens,
            Integer compressionTotalTokens
    ) {
    }

    private record CompressionCheck(
            int tokenCount,
            int threshold,
            ContextBudget budget,
            int fixedTokens,
            List<ChatMessage> runtimeSystem
    ) {
        private boolean exceeded() {
            return tokenCount >= threshold;
        }

        private List<ChatMessage> withRuntimeSystem(List<ChatMessage> messages) {
            if (runtimeSystem.isEmpty()) {
                return messages;
            }
            List<ChatMessage> combined = new ArrayList<>(runtimeSystem.size() + messages.size());
            combined.addAll(runtimeSystem);
            combined.addAll(messages);
            return combined;
        }
    }
}
