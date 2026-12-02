package edu.zsc.ai.domain.service.ai.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.ChatMessageType;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.MemoryUtil;
import edu.zsc.ai.api.model.request.ErQueryFocus;
import edu.zsc.ai.common.enums.ai.MessageStatusEnum;
import edu.zsc.ai.domain.service.agent.ErQueryFocusAttachment;
import edu.zsc.ai.domain.mapper.ai.AiMessageMapper;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec.CompressionMetadata;
import edu.zsc.ai.domain.service.ai.AiMessageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiMessageServiceImpl extends ServiceImpl<AiMessageMapper, StoredChatMessage>
        implements AiMessageService {

    private static final Object[] CONVERSATION_LOCKS = new Object[64];

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    static {
        for (int i = 0; i < CONVERSATION_LOCKS.length; i++) {
            CONVERSATION_LOCKS[i] = new Object();
        }
    }

    private static Object conversationLock(Long conversationId) {
        int hash = Long.hashCode(Objects.requireNonNull(conversationId, "conversationId"));
        return CONVERSATION_LOCKS[Math.floorMod(hash, CONVERSATION_LOCKS.length)];
    }

    @Override
    public List<StoredChatMessage> getByConversationIdOrderByCreatedAtAsc(Long conversationId) {
        LambdaQueryWrapper<StoredChatMessage> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StoredChatMessage::getConversationId, conversationId)
                .orderByAsc(StoredChatMessage::getCreatedAt)
                .orderByAsc(StoredChatMessage::getId);
        return list(wrapper);
    }

    @Override
    public List<StoredChatMessage> getActiveByConversationIdOrderByCreatedAtAsc(Long conversationId) {
        LambdaQueryWrapper<StoredChatMessage> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StoredChatMessage::getConversationId, conversationId)
                .ne(StoredChatMessage::getStatus, MessageStatusEnum.COMPRESSED.getCode())
                .ne(StoredChatMessage::getStatus, MessageStatusEnum.DELETED.getCode())
                .orderByAsc(StoredChatMessage::getCreatedAt)
                .orderByAsc(StoredChatMessage::getId);
        return list(wrapper);
    }

    @Override
    public List<StoredChatMessage> getActiveMessagesForAutoWrite(Long conversationId) {
        return getMessagesForAutoWriteAfter(conversationId, null);
    }

    @Override
    public List<StoredChatMessage> getMessagesForAutoWriteAfter(Long conversationId, Long lastProcessedMessageId) {
        LambdaQueryWrapper<StoredChatMessage> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StoredChatMessage::getConversationId, conversationId)
                .ne(StoredChatMessage::getStatus, MessageStatusEnum.DELETED.getCode())
                .ne(StoredChatMessage::getRole, "SYSTEM")
                .gt(lastProcessedMessageId != null, StoredChatMessage::getId, lastProcessedMessageId)
                .orderByAsc(StoredChatMessage::getId);
        // Compressed originals remain evidence. Summary records cannot replace unseen tool results.
        return list(wrapper);
    }

    @Override
    public void saveBatchMessages(List<StoredChatMessage> messages) {
        saveBatch(messages);
    }

    @Override
    @Transactional
    public int removeByConversationId(Long conversationId) {
        LambdaQueryWrapper<StoredChatMessage> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StoredChatMessage::getConversationId, conversationId);
        int count = (int) count(wrapper);
        if (count == 0) {
            return 0;
        }
        remove(wrapper);
        log.debug("Deleted {} messages for conversation {}", count, conversationId);
        return count;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void replaceConversationMessages(Long conversationId, List<ChatMessage> messages) {
        if (jdbcTemplate != null) {
            jdbcTemplate.queryForObject("SELECT pg_advisory_xact_lock(?::bigint)", Object.class, conversationId);
        }
        synchronized (conversationLock(conversationId)) {
            List<StoredChatMessage> storedAll = getByConversationIdOrderByCreatedAtAsc(conversationId);
            List<StoredChatMessage> activeStored = storedAll.stream()
                    .filter(message -> !isCompressed(message) && !isDeleted(message))
                    .toList();
            List<ChatMessage> normalizedIncoming = messages.stream()
                    .map(MemoryUtil::normalizeUserMessage)
                    .toList();

            if (activeStored.isEmpty()) {
                appendMessages(conversationId, normalizedIncoming, nextBaseTime(storedAll));
                return;
            }

            List<StoredChatMessage> activeViewStored = toModelView(activeStored);
            List<ChatMessage> activeExisting = activeViewStored.stream()
                    .map(this::deserializeMessage)
                    .toList();
            int commonPrefix = commonPrefixLength(activeExisting, normalizedIncoming);
            if (commonPrefix == activeExisting.size()) {
                appendMessages(conversationId, normalizedIncoming.subList(commonPrefix, normalizedIncoming.size()),
                        nextBaseTime(storedAll));
                return;
            }

            if (isCompressionSync(normalizedIncoming)
                    && syncCompressionResult(conversationId, storedAll, activeViewStored, activeExisting, normalizedIncoming)) {
                return;
            }
            throw new IllegalStateException("Active message view conflict for conversation " + conversationId);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void appendConversationMessages(Long conversationId, List<ChatMessage> messages) {
        if (jdbcTemplate != null) {
            jdbcTemplate.queryForObject("SELECT pg_advisory_xact_lock(?::bigint)", Object.class, conversationId);
        }
        synchronized (conversationLock(conversationId)) {
            List<StoredChatMessage> storedAll = getByConversationIdOrderByCreatedAtAsc(conversationId);
            List<StoredChatMessage> activeStored = storedAll.stream()
                    .filter(message -> !isCompressed(message) && !isDeleted(message))
                    .toList();
            List<ChatMessage> normalizedIncoming = messages.stream()
                    .map(MemoryUtil::normalizeUserMessage)
                    .toList();
            if (activeStored.isEmpty()) {
                appendMessages(conversationId, normalizedIncoming, nextBaseTime(storedAll));
                return;
            }

            List<StoredChatMessage> activeViewStored = toModelView(activeStored);
            List<ChatMessage> activeExisting = activeViewStored.stream()
                    .map(this::deserializeMessage)
                    .toList();
            int appendFrom = findAppendAnchor(storedAll, activeViewStored, activeExisting, normalizedIncoming);
            appendMessages(conversationId, normalizedIncoming.subList(appendFrom, normalizedIncoming.size()),
                    nextBaseTime(storedAll));
        }
    }

    @Override
    public void saveErFocusOnLatestUserMessage(Long conversationId, String attachmentJson) {
        if (conversationId == null || StringUtils.isBlank(attachmentJson)) {
            return;
        }
        List<StoredChatMessage> messages = getByConversationIdOrderByCreatedAtAsc(conversationId);
        for (int i = messages.size() - 1; i >= 0; i--) {
            StoredChatMessage message = messages.get(i);
            if (!ChatMessageType.USER.name().equals(message.getRole())) {
                continue;
            }
            if (StringUtils.isBlank(message.getAttachment())) {
                updateAttachment(message.getId(), attachmentJson);
            }
            return;
        }
    }

    @Override
    public List<ErQueryFocus> listErFocuses(Long conversationId) {
        if (conversationId == null) {
            return List.of();
        }
        List<ErQueryFocus> focuses = new ArrayList<>();
        for (StoredChatMessage message : getByConversationIdOrderByCreatedAtAsc(conversationId)) {
            ErQueryFocus focus = ErQueryFocusAttachment.read(message.getAttachment());
            if (focus != null) {
                focuses.add(focus);
            }
        }
        return focuses;
    }

    private void updateAttachment(Long id, String attachmentJson) {
        if (id == null) {
            return;
        }
        LambdaUpdateWrapper<StoredChatMessage> wrapper = new LambdaUpdateWrapper<>();
        wrapper.eq(StoredChatMessage::getId, id)
                .set(StoredChatMessage::getAttachment, attachmentJson)
                .set(StoredChatMessage::getUpdatedAt, LocalDateTime.now());
        update(wrapper);
    }

    @Override
    public void updateLastAiMessageTokenCount(Long conversationId, Integer tokenCount) {
        if (conversationId == null || tokenCount == null) {
            return;
        }

        // Find the last AI message
        LambdaQueryWrapper<StoredChatMessage> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(StoredChatMessage::getConversationId, conversationId)
                .eq(StoredChatMessage::getRole, ChatMessageType.AI.name())
                .orderByDesc(StoredChatMessage::getCreatedAt)
                .orderByDesc(StoredChatMessage::getId)
                .last("LIMIT 1");

        StoredChatMessage lastAiMessage = getOne(queryWrapper);
        if (lastAiMessage == null) {
            log.warn("No AI message found for conversation {}", conversationId);
            return;
        }

        // Update token count
        LambdaUpdateWrapper<StoredChatMessage> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(StoredChatMessage::getId, lastAiMessage.getId())
                .set(StoredChatMessage::getTokenCount, tokenCount)
                .set(StoredChatMessage::getUpdatedAt, java.time.LocalDateTime.now());

        boolean updated = update(updateWrapper);
        if (updated) {
            log.info("Updated token count for message {} in conversation {}: {} tokens",
                    lastAiMessage.getId(), conversationId, tokenCount);
        }
    }

    private boolean syncCompressionResult(Long conversationId,
                                          List<StoredChatMessage> storedAll,
                                          List<StoredChatMessage> activeStored,
                                          List<ChatMessage> activeExisting,
                                          List<ChatMessage> normalizedIncoming) {
        List<ChatMessage> keptMessages = normalizedIncoming.subList(1, normalizedIncoming.size());
        int suffixStart = findSuffixStart(activeExisting, keptMessages);
        if (suffixStart <= 0) {
            return false;
        }

        List<StoredChatMessage> covered = activeStored.subList(0, suffixStart);
        CompressionMetadata metadata = new CompressionMetadata(
                1,
                nextSummaryVersion(activeStored),
                activeStored.get(0).getId(),
                activeStored.get(activeStored.size() - 1).getId(),
                covered.get(0).getId(),
                covered.get(covered.size() - 1).getId(),
                suffixStart < activeStored.size() ? activeStored.get(suffixStart).getId() : null
        );
        markCompressed(covered);
        appendSummary(conversationId, normalizedIncoming.get(0), metadata, nextBaseTime(storedAll));
        return true;
    }

    private long nextSummaryVersion(List<StoredChatMessage> activeStored) {
        return activeStored.stream()
                .filter(this::isCompressionSummary)
                .findFirst()
                .flatMap(message -> StoredChatMessageCodec.readCompressionMetadata(message.getData()))
                .map(CompressionMetadata::summaryVersion)
                .orElse(0L) + 1;
    }

    private void appendMessages(Long conversationId, List<ChatMessage> messages, LocalDateTime baseTime) {
        appendMessages(conversationId, messages, baseTime, null);
    }

    private void appendSummary(Long conversationId,
                               ChatMessage summary,
                               CompressionMetadata metadata,
                               LocalDateTime baseTime) {
        appendMessages(conversationId, List.of(summary), baseTime, metadata);
    }

    private void appendMessages(Long conversationId,
                                List<ChatMessage> messages,
                                LocalDateTime baseTime,
                                CompressionMetadata summaryMetadata) {
        if (CollectionUtils.isEmpty(messages)) {
            return;
        }

        List<StoredChatMessage> toSave = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage normalized = messages.get(i);
            String data = summaryMetadata == null
                    ? StoredChatMessageCodec.serialize(normalized)
                    : StoredChatMessageCodec.serializeSummary(normalized, summaryMetadata);
            toSave.add(StoredChatMessage.builder()
                    .conversationId(conversationId)
                    .role(normalized.type().name())
                    .tokenCount(0)
                    .status(resolveStatus(normalized))
                    .data(data)
                    .createdAt(baseTime.plusNanos(i * 1000L))
                    .updatedAt(baseTime)
                    .build());
        }
        saveBatchMessages(toSave);
    }

    private void markCompressed(List<StoredChatMessage> messages) {
        if (CollectionUtils.isEmpty(messages)) {
            return;
        }
        List<Long> ids = messages.stream()
                .map(StoredChatMessage::getId)
                .filter(Objects::nonNull)
                .toList();
        if (ids.isEmpty()) {
            return;
        }
        markCompressedByIds(ids);
    }

    protected void markCompressedByIds(List<Long> ids) {
        LambdaUpdateWrapper<StoredChatMessage> wrapper = new LambdaUpdateWrapper<>();
        wrapper.in(StoredChatMessage::getId, ids)
                .set(StoredChatMessage::getStatus, MessageStatusEnum.COMPRESSED.getCode())
                .set(StoredChatMessage::getUpdatedAt, LocalDateTime.now());
        update(wrapper);
    }

    private LocalDateTime nextBaseTime(List<StoredChatMessage> storedAll) {
        return storedAll.stream()
                .map(StoredChatMessage::getCreatedAt)
                .filter(Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .orElse(LocalDateTime.now())
                .plusNanos(1000L);
    }

    private List<StoredChatMessage> toModelView(List<StoredChatMessage> activeStored) {
        int summaryIndex = -1;
        for (int i = 0; i < activeStored.size(); i++) {
            if (isCompressionSummary(activeStored.get(i))) {
                if (summaryIndex >= 0) {
                    throw new IllegalStateException("Multiple active compression summaries found");
                }
                summaryIndex = i;
            }
        }
        if (summaryIndex <= 0) {
            return activeStored;
        }
        List<StoredChatMessage> ordered = new ArrayList<>(activeStored.size());
        ordered.add(activeStored.get(summaryIndex));
        for (int i = 0; i < activeStored.size(); i++) {
            if (i != summaryIndex) {
                ordered.add(activeStored.get(i));
            }
        }
        return ordered;
    }

    private boolean isCompressionSync(List<ChatMessage> normalizedIncoming) {
        return !normalizedIncoming.isEmpty()
                && ChatMemoryCompressor.isCompactionContextMessage(normalizedIncoming.get(0));
    }

    private int resolveStatus(ChatMessage message) {
        return ChatMemoryCompressor.isCompactionContextMessage(message)
                ? MessageStatusEnum.COMPRESSION_SUMMARY.getCode()
                : MessageStatusEnum.NORMAL.getCode();
    }

    private boolean isCompressed(StoredChatMessage message) {
        return Objects.equals(message.getStatus(), MessageStatusEnum.COMPRESSED.getCode());
    }

    private boolean isDeleted(StoredChatMessage message) {
        return Objects.equals(message.getStatus(), MessageStatusEnum.DELETED.getCode());
    }

    private boolean isCompressionSummary(StoredChatMessage message) {
        return Objects.equals(message.getStatus(), MessageStatusEnum.COMPRESSION_SUMMARY.getCode());
    }

    private ChatMessage deserializeMessage(StoredChatMessage storedMessage) {
        return MemoryUtil.normalizeUserMessage(StoredChatMessageCodec.deserialize(storedMessage.getData()));
    }

    private int findAppendAnchor(List<StoredChatMessage> storedAll,
                                 List<StoredChatMessage> activeViewStored,
                                 List<ChatMessage> activeExisting,
                                 List<ChatMessage> normalizedIncoming) {
        int commonPrefix = commonPrefixLength(activeExisting, normalizedIncoming);
        if (commonPrefix == activeExisting.size()) {
            return commonPrefix;
        }

        int firstRequired = isCompressionSummary(activeViewStored.get(0)) ? 1 : 0;
        List<ChatMessage> required = firstRequired >= activeExisting.size()
                ? storedAll.stream().filter(message -> !isCompressionSummary(message))
                        .map(this::deserializeMessage).toList()
                : activeExisting.subList(firstRequired, activeExisting.size());
        if (required.isEmpty()) {
            throw new IllegalStateException("Unable to locate append anchor in framework history");
        }

        ChatMessage lastRequired = required.get(required.size() - 1);
        int candidates = 0;
        for (ChatMessage message : normalizedIncoming) {
            if (messagesEqual(lastRequired, message)) {
                candidates++;
            }
        }
        if (candidates != 1) {
            throw new IllegalStateException("Ambiguous append anchor in framework history");
        }

        int appendFrom = -1;
        int incomingIndex = normalizedIncoming.size() - 1;
        for (int existingIndex = required.size() - 1; existingIndex >= 0; existingIndex--) {
            while (incomingIndex >= 0
                    && !messagesEqual(required.get(existingIndex), normalizedIncoming.get(incomingIndex))) {
                incomingIndex--;
            }
            if (incomingIndex < 0) {
                throw new IllegalStateException("Unable to locate append anchor in framework history");
            }
            if (existingIndex == required.size() - 1) {
                appendFrom = incomingIndex + 1;
            }
            incomingIndex--;
        }
        return appendFrom;
    }

    private int commonPrefixLength(List<ChatMessage> existing, List<ChatMessage> incoming) {
        int max = Math.min(existing.size(), incoming.size());
        int index = 0;
        while (index < max && messagesEqual(existing.get(index), incoming.get(index))) {
            index++;
        }
        return index;
    }

    private int findSuffixStart(List<ChatMessage> existing, List<ChatMessage> suffix) {
        if (suffix.isEmpty()) {
            return existing.size();
        }
        if (suffix.size() > existing.size()) {
            return -1;
        }
        int start = existing.size() - suffix.size();
        for (int i = 0; i < suffix.size(); i++) {
            if (!messagesEqual(existing.get(start + i), suffix.get(i))) {
                return -1;
            }
        }
        return start;
    }

    private boolean messagesEqual(ChatMessage left, ChatMessage right) {
        return ChatMessageSerializer.messageToJson(left).equals(ChatMessageSerializer.messageToJson(right));
    }
}
