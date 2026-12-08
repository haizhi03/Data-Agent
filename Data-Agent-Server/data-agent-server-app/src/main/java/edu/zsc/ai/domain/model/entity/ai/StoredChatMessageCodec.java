package edu.zsc.ai.domain.model.entity.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;

import java.util.Optional;

public final class StoredChatMessageCodec {

    private static final String INTERNAL_EXTENSION = "__dataAgent";
    private static final String COMPRESSION_METADATA = "compression";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private StoredChatMessageCodec() {
    }

    public static String serialize(ChatMessage message) {
        return ChatMessageSerializer.messageToJson(message);
    }

    public static String serializeSummary(ChatMessage message, CompressionMetadata metadata) {
        try {
            ObjectNode root = readObject(ChatMessageSerializer.messageToJson(message));
            ObjectNode extension = root.withObject(INTERNAL_EXTENSION);
            extension.set(COMPRESSION_METADATA, OBJECT_MAPPER.valueToTree(metadata));
            return OBJECT_MAPPER.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to serialize stored chat message", e);
        }
    }

    public static ChatMessage deserialize(String data) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(data);
            if (!(root instanceof ObjectNode objectNode) || !objectNode.has(INTERNAL_EXTENSION)) {
                return ChatMessageDeserializer.messageFromJson(data);
            }
            ObjectNode stripped = objectNode.deepCopy();
            stripped.remove(INTERNAL_EXTENSION);
            return ChatMessageDeserializer.messageFromJson(OBJECT_MAPPER.writeValueAsString(stripped));
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to deserialize stored chat message", e);
        }
    }

    public static Optional<CompressionMetadata> readCompressionMetadata(String data) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(data);
            if (!(root instanceof ObjectNode objectNode)) {
                return Optional.empty();
            }
            JsonNode metadata = objectNode.path(INTERNAL_EXTENSION).path(COMPRESSION_METADATA);
            if (metadata.isMissingNode()) {
                return Optional.empty();
            }
            return Optional.of(OBJECT_MAPPER.treeToValue(metadata, CompressionMetadata.class));
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to read stored chat message metadata", e);
        }
    }

    private static ObjectNode readObject(String data) throws Exception {
        JsonNode root = OBJECT_MAPPER.readTree(data);
        if (!(root instanceof ObjectNode objectNode)) {
            throw new IllegalArgumentException("Stored chat message must be a JSON object");
        }
        return objectNode;
    }

    public record CompressionMetadata(
            int metadataVersion,
            long summaryVersion,
            Long sourceFirstMessageId,
            Long sourceLastMessageId,
            Long coveredFirstMessageId,
            Long coveredLastMessageId,
            Long firstKeptMessageId
    ) {
        public CompressionMetadata {
            if (metadataVersion != 1) {
                throw new IllegalArgumentException("Unsupported compression metadata version: " + metadataVersion);
            }
            if (summaryVersion < 1) {
                throw new IllegalArgumentException("Summary version must be positive");
            }
            if (sourceFirstMessageId == null || sourceLastMessageId == null
                    || coveredFirstMessageId == null || coveredLastMessageId == null) {
                throw new IllegalArgumentException("Compression source and covered boundaries are required");
            }
        }
    }
}
