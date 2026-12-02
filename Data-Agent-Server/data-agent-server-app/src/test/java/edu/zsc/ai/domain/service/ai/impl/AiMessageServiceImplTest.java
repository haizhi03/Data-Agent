package edu.zsc.ai.domain.service.ai.impl;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import edu.zsc.ai.common.enums.ai.MessageStatusEnum;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.CustomChatMemoryStore;
import edu.zsc.ai.config.ai.LangChain4jConfig;
import edu.zsc.ai.domain.service.ai.AiConversationService;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec.CompressionMetadata;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class AiMessageServiceImplTest {

    @Test
    void reopeningCompressedConversationKeepsSummaryAndRuntimeSystemPrompt() {
        ChatMessage keptUser = UserMessage.from("retained user");
        ChatMessage keptAi = AiMessage.from("retained answer");
        ChatMessage summary = compactionContext("previous task state");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, keptUser, MessageStatusEnum.NORMAL, 0),
                stored(2L, keptAi, MessageStatusEnum.NORMAL, 1),
                stored(3L, summary, MessageStatusEnum.COMPRESSION_SUMMARY, 2)));
        CustomChatMemoryStore store = new CustomChatMemoryStore(service,
                mock(AiConversationService.class), mock(ChatMemoryCompressor.class));
        var provider = new LangChain4jConfig(store).chatMemoryProvider();
        var memory = provider.get("1:10:model");
        SystemMessage policy = SystemMessage.from("current agent system policy");

        memory.add(policy);
        memory.add(UserMessage.from("continue task"));
        memory.add(AiMessage.from("next answer"));

        assertEquals(List.of(policy, summary, keptUser, keptAi,
                UserMessage.from("continue task"), AiMessage.from("next answer")), memory.messages());
        assertEquals(5, service.messages.size());
        assertEquals(MessageStatusEnum.COMPRESSION_SUMMARY.getCode(), service.message(3L).getStatus());
        assertEquals(List.of(summary, keptUser, keptAi, UserMessage.from("continue task"),
                AiMessage.from("next answer")), store.getMessages("1:10:model"));

        var reopened = provider.get("1:10:model");
        SystemMessage updatedPolicy = SystemMessage.from("updated runtime policy");
        reopened.add(updatedPolicy);
        assertEquals(updatedPolicy, reopened.messages().get(0));
        assertEquals(summary, reopened.messages().get(1));
        reopened.set(reopened.messages());
        assertEquals(5, service.messages.size());
    }

    @Test
    void replaceConversationMessages_compressionSyncMarksOldActivePrefixAndAppendsSummary() {
        ChatMessage oldUser = UserMessage.from("old user");
        ChatMessage oldAi = AiMessage.from("old ai");
        ChatMessage keptUser = UserMessage.from("kept user");
        ChatMessage keptAi = AiMessage.from("kept ai");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, oldUser, MessageStatusEnum.NORMAL, 0),
                stored(2L, oldAi, MessageStatusEnum.NORMAL, 1),
                stored(3L, keptUser, MessageStatusEnum.NORMAL, 2),
                stored(4L, keptAi, MessageStatusEnum.NORMAL, 3)
        ));

        ChatMessage context = compactionContext("old history");
        service.replaceConversationMessages(10L, List.of(context, keptUser, keptAi));

        assertEquals(MessageStatusEnum.COMPRESSED.getCode(), service.message(1L).getStatus());
        assertEquals(MessageStatusEnum.COMPRESSED.getCode(), service.message(2L).getStatus());
        assertEquals(MessageStatusEnum.NORMAL.getCode(), service.message(3L).getStatus());
        assertEquals(MessageStatusEnum.NORMAL.getCode(), service.message(4L).getStatus());
        assertEquals(5, service.messages.size());

        StoredChatMessage appended = service.messages.get(4);
        assertEquals("SYSTEM", appended.getRole());
        assertEquals(MessageStatusEnum.COMPRESSION_SUMMARY.getCode(), appended.getStatus());
        assertInstanceOf(SystemMessage.class, StoredChatMessageCodec.deserialize(appended.getData()));
        CompressionMetadata metadata = StoredChatMessageCodec.readCompressionMetadata(appended.getData()).orElseThrow();
        assertEquals(1, metadata.metadataVersion());
        assertEquals(1L, metadata.summaryVersion());
        assertEquals(1L, metadata.sourceFirstMessageId());
        assertEquals(4L, metadata.sourceLastMessageId());
        assertEquals(1L, metadata.coveredFirstMessageId());
        assertEquals(2L, metadata.coveredLastMessageId());
        assertEquals(3L, metadata.firstKeptMessageId());
        assertTrue(appended.getCreatedAt().isAfter(service.message(4L).getCreatedAt()));
    }

    @Test
    void replaceConversationMessages_keepsIncomingOrderWhenNoCompressionSync() {
        ChatMessage context = compactionContext("history");
        ChatMessage user = UserMessage.from("u1");
        TestAiMessageService service = new TestAiMessageService(List.of());

        service.replaceConversationMessages(10L, List.of(context, user));

        assertEquals(2, service.messages.size());
        assertEquals("SYSTEM", service.messages.get(0).getRole());
        assertEquals(MessageStatusEnum.COMPRESSION_SUMMARY.getCode(), service.messages.get(0).getStatus());
        assertEquals("USER", service.messages.get(1).getRole());
        assertEquals(MessageStatusEnum.NORMAL.getCode(), service.messages.get(1).getStatus());
    }

    @Test
    void replaceConversationMessages_appendsAfterCompressionWithoutChangingExistingIds() {
        ChatMessage oldUser = UserMessage.from("old user");
        ChatMessage oldAi = AiMessage.from("old ai");
        ChatMessage keptUser = UserMessage.from("kept user");
        ChatMessage keptAi = AiMessage.from("kept ai");
        ChatMessage summary = compactionContext("old history");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, oldUser, MessageStatusEnum.COMPRESSED, 0),
                stored(2L, oldAi, MessageStatusEnum.COMPRESSED, 1),
                stored(3L, keptUser, MessageStatusEnum.NORMAL, 2),
                stored(4L, keptAi, MessageStatusEnum.NORMAL, 3),
                stored(5L, summary, MessageStatusEnum.COMPRESSION_SUMMARY, 4)
        ));
        ChatMessage newUser = UserMessage.from("new user");

        service.replaceConversationMessages(10L, List.of(summary, keptUser, keptAi, newUser));

        assertEquals(6, service.messages.size());
        assertEquals(3L, service.message(3L).getId());
        assertEquals(4L, service.message(4L).getId());
        assertEquals(5L, service.message(5L).getId());
        assertEquals(MessageStatusEnum.COMPRESSION_SUMMARY.getCode(), service.message(5L).getStatus());
        assertEquals("new user", ((UserMessage) ChatMessageDeserializer.messageFromJson(
                service.messages.get(5).getData())).singleText());
    }

    @Test
    void appendConversationMessages_appendsOnlyNewSuffixWhenFrameworkHasPreCompressionHistory() {
        ChatMessage oldUser = UserMessage.from("old user");
        ChatMessage oldAi = AiMessage.from("old ai");
        ChatMessage keptUser = UserMessage.from("kept user");
        ChatMessage keptAi = AiMessage.from("kept ai");
        ChatMessage summary = compactionContext("old history");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, oldUser, MessageStatusEnum.COMPRESSED, 0),
                stored(2L, oldAi, MessageStatusEnum.COMPRESSED, 1),
                stored(3L, keptUser, MessageStatusEnum.NORMAL, 2),
                stored(4L, keptAi, MessageStatusEnum.NORMAL, 3),
                stored(5L, summary, MessageStatusEnum.COMPRESSION_SUMMARY, 4)
        ));
        List<ChatMessage> frameworkHistory = List.of(
                oldUser, oldAi, keptUser, keptAi, AiMessage.from("new response"));

        service.appendConversationMessages(10L, frameworkHistory);
        service.appendConversationMessages(10L, frameworkHistory);

        assertEquals(6, service.messages.size());
        assertEquals(3L, service.message(3L).getId());
        assertEquals(4L, service.message(4L).getId());
        assertEquals(5L, service.message(5L).getId());
        assertEquals("new response", ((AiMessage) ChatMessageDeserializer.messageFromJson(
                service.messages.get(5).getData())).text());
    }

    @Test
    void appendConversationMessages_rejectsRepeatedNewMessagesInsteadOfDroppingThem() {
        ChatMessage user = UserMessage.from("x");
        ChatMessage ai = AiMessage.from("y");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, user, MessageStatusEnum.NORMAL, 0),
                stored(2L, ai, MessageStatusEnum.NORMAL, 1),
                stored(3L, compactionContext("summary"), MessageStatusEnum.COMPRESSION_SUMMARY, 2)));

        assertThrows(IllegalStateException.class, () -> service.appendConversationMessages(
                10L, List.of(user, ai, user, ai)));

        assertEquals(3, service.messages.size());
    }

    @Test
    void appendConversationMessages_appendsResponseWhenActiveViewContainsOnlySummary() {
        ChatMessage oldUser = UserMessage.from("old user");
        ChatMessage summary = compactionContext("summary");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, oldUser, MessageStatusEnum.COMPRESSED, 0),
                stored(2L, summary, MessageStatusEnum.COMPRESSION_SUMMARY, 1)));

        service.appendConversationMessages(10L, List.of(oldUser, AiMessage.from("new response")));
        service.appendConversationMessages(10L, List.of(summary, AiMessage.from("new response")));

        assertEquals(3, service.messages.size());
        assertEquals("new response", ((AiMessage) ChatMessageDeserializer.messageFromJson(
                service.messages.get(2).getData())).text());
    }

    @Test
    void appendConversationMessages_rejectsHistoryWithoutPersistedAnchor() {
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, UserMessage.from("existing"), MessageStatusEnum.NORMAL, 0)));

        assertThrows(IllegalStateException.class, () -> service.appendConversationMessages(
                10L, List.of(UserMessage.from("different history"), AiMessage.from("new response"))));

        assertEquals(1, service.messages.size());
        assertEquals(1L, service.message(1L).getId());
    }

    @Test
    void replaceConversationMessages_retriesCompressedViewWithoutRebuildingMessages() {
        ChatMessage keptUser = UserMessage.from("kept user");
        ChatMessage keptAi = AiMessage.from("kept ai");
        ChatMessage summary = compactionContext("old history");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, UserMessage.from("old user"), MessageStatusEnum.COMPRESSED, 0),
                stored(2L, keptUser, MessageStatusEnum.NORMAL, 1),
                stored(3L, keptAi, MessageStatusEnum.NORMAL, 2),
                stored(4L, summary, MessageStatusEnum.COMPRESSION_SUMMARY, 3)
        ));

        service.replaceConversationMessages(10L, List.of(summary, keptUser, keptAi));

        assertEquals(4, service.messages.size());
        assertEquals(2L, service.message(2L).getId());
        assertEquals(3L, service.message(3L).getId());
        assertEquals(4L, service.message(4L).getId());
    }

    @Test
    void replaceConversationMessages_incrementsSummaryVersionAndKeepsRetainedMessageIds() {
        ChatMessage oldKept = UserMessage.from("old kept");
        ChatMessage kept = AiMessage.from("kept ai");
        ChatMessage oldSummary = compactionContext("version four");
        StoredChatMessage oldSummaryRecord = stored(3L, oldSummary, MessageStatusEnum.COMPRESSION_SUMMARY, 2);
        oldSummaryRecord.setData(StoredChatMessageCodec.serializeSummary(oldSummary,
                new CompressionMetadata(1, 4, 1L, 3L, 1L, 1L, 2L)));
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, UserMessage.from("compressed"), MessageStatusEnum.COMPRESSED, 0),
                stored(2L, oldKept, MessageStatusEnum.NORMAL, 1),
                oldSummaryRecord,
                stored(4L, kept, MessageStatusEnum.NORMAL, 3)
        ));

        service.replaceConversationMessages(10L, List.of(compactionContext("version five"), kept));

        assertEquals(MessageStatusEnum.COMPRESSED.getCode(), service.message(2L).getStatus());
        assertEquals(MessageStatusEnum.COMPRESSED.getCode(), service.message(3L).getStatus());
        assertEquals(MessageStatusEnum.NORMAL.getCode(), service.message(4L).getStatus());
        StoredChatMessage newSummary = service.message(100L);
        CompressionMetadata metadata = StoredChatMessageCodec.readCompressionMetadata(newSummary.getData()).orElseThrow();
        assertEquals(5L, metadata.summaryVersion());
        assertEquals(3L, metadata.sourceFirstMessageId());
        assertEquals(4L, metadata.sourceLastMessageId());
        assertEquals(3L, metadata.coveredFirstMessageId());
        assertEquals(2L, metadata.coveredLastMessageId());
        assertEquals(4L, metadata.firstKeptMessageId());
    }

    @Test
    void replaceConversationMessages_rejectsStaleCompressionAfterConcurrentAppend() {
        ChatMessage kept = UserMessage.from("kept");
        ChatMessage oldSummary = compactionContext("old summary");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, UserMessage.from("compressed"), MessageStatusEnum.COMPRESSED, 0),
                stored(2L, kept, MessageStatusEnum.NORMAL, 1),
                stored(3L, oldSummary, MessageStatusEnum.COMPRESSION_SUMMARY, 2),
                stored(4L, AiMessage.from("concurrent append"), MessageStatusEnum.NORMAL, 3)
        ));

        assertThrows(IllegalStateException.class, () -> service.replaceConversationMessages(
                10L, List.of(compactionContext("stale summary"), kept)));

        assertEquals(4, service.messages.size());
        assertEquals(MessageStatusEnum.NORMAL.getCode(), service.message(2L).getStatus());
        assertEquals(MessageStatusEnum.COMPRESSION_SUMMARY.getCode(), service.message(3L).getStatus());
        assertEquals(MessageStatusEnum.NORMAL.getCode(), service.message(4L).getStatus());
    }

    @Test
    void replaceConversationMessages_rejectsDivergentViewWithoutDeletingActiveMessages() {
        ChatMessage existingUser = UserMessage.from("existing user");
        ChatMessage existingAi = AiMessage.from("existing ai");
        TestAiMessageService service = new TestAiMessageService(List.of(
                stored(1L, existingUser, MessageStatusEnum.NORMAL, 0),
                stored(2L, existingAi, MessageStatusEnum.NORMAL, 1)
        ));

        assertThrows(IllegalStateException.class, () -> service.replaceConversationMessages(
                10L, List.of(UserMessage.from("divergent user"), AiMessage.from("divergent ai"))));

        assertEquals(2, service.messages.size());
        assertEquals(1L, service.message(1L).getId());
        assertEquals(2L, service.message(2L).getId());
    }

    private static StoredChatMessage stored(Long id, ChatMessage message, MessageStatusEnum status, int offsetNanos) {
        LocalDateTime createdAt = LocalDateTime.of(2026, 5, 11, 10, 0).plusNanos(offsetNanos * 1000L);
        return StoredChatMessage.builder()
                .id(id)
                .conversationId(10L)
                .role(message.type().name())
                .tokenCount(0)
                .data(ChatMessageSerializer.messageToJson(message))
                .status(status.getCode())
                .createdAt(createdAt)
                .updatedAt(createdAt)
                .build();
    }

    private static ChatMessage compactionContext(String body) {
        return SystemMessage.from("""
                This Data-Agent conversation continues from compacted context. Use the summary below as prior-task state for database and tool work. Do not ask follow-up questions unless they are required to complete the user's request.

                Summary:
                %s

                Recent messages are preserved verbatim after this compaction context.

                Resume the conversation directly from the latest user message. Do not mention this compaction context.""".formatted(body));
    }

    private static final class TestAiMessageService extends AiMessageServiceImpl {
        private final List<StoredChatMessage> messages = new ArrayList<>();
        private long nextId = 100L;

        private TestAiMessageService(List<StoredChatMessage> seed) {
            messages.addAll(seed);
        }

        @Override
        public List<StoredChatMessage> getActiveByConversationIdOrderByCreatedAtAsc(Long conversationId) {
            return getByConversationIdOrderByCreatedAtAsc(conversationId).stream()
                    .filter(message -> message.getStatus() != MessageStatusEnum.COMPRESSED.getCode()
                            && message.getStatus() != MessageStatusEnum.DELETED.getCode()).toList();
        }

        @Override
        public List<StoredChatMessage> getByConversationIdOrderByCreatedAtAsc(Long conversationId) {
            return messages.stream()
                    .filter(message -> conversationId.equals(message.getConversationId()))
                    .sorted((left, right) -> {
                        int created = left.getCreatedAt().compareTo(right.getCreatedAt());
                        if (created != 0) {
                            return created;
                        }
                        return Long.compare(left.getId(), right.getId());
                    })
                    .toList();
        }

        @Override
        public void saveBatchMessages(List<StoredChatMessage> toSave) {
            for (StoredChatMessage message : toSave) {
                message.setId(nextId++);
                messages.add(message);
            }
        }

        @Override
        protected void markCompressedByIds(List<Long> ids) {
            for (StoredChatMessage message : messages) {
                if (ids.contains(message.getId())) {
                    message.setStatus(MessageStatusEnum.COMPRESSED.getCode());
                }
            }
        }

        @Override
        public boolean removeByIds(java.util.Collection<?> list) {
            messages.removeIf(message -> list.contains(message.getId()));
            return true;
        }

        private StoredChatMessage message(Long id) {
            return messages.stream()
                    .filter(message -> id.equals(message.getId()))
                    .findFirst()
                    .orElseThrow();
        }
    }
}
