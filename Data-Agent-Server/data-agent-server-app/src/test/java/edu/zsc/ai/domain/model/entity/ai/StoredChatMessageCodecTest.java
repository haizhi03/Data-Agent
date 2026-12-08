package edu.zsc.ai.domain.model.entity.ai;

import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec.CompressionMetadata;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoredChatMessageCodecTest {

    @Test
    void summaryMetadataRoundTripStripsInternalExtensionFromLangChainMessage() {
        SystemMessage summary = SystemMessage.from("summary");
        CompressionMetadata metadata = new CompressionMetadata(1, 3, 10L, 20L, 10L, 15L, 16L);

        String data = StoredChatMessageCodec.serializeSummary(summary, metadata);

        assertEquals(metadata, StoredChatMessageCodec.readCompressionMetadata(data).orElseThrow());
        SystemMessage decoded = assertInstanceOf(SystemMessage.class, StoredChatMessageCodec.deserialize(data));
        assertEquals("summary", decoded.text());
        assertFalse(decoded.text().contains("__dataAgent"));
        assertTrue(data.contains("\"metadataVersion\":1"));
        assertTrue(data.contains("\"coveredFirstMessageId\":10"));
        assertTrue(data.contains("\"firstKeptMessageId\":16"));
    }

    @Test
    void legacyMessageJsonRemainsCompatible() {
        UserMessage message = UserMessage.from("legacy");
        String data = ChatMessageSerializer.messageToJson(message);

        UserMessage decoded = assertInstanceOf(UserMessage.class, StoredChatMessageCodec.deserialize(data));

        assertEquals("legacy", decoded.singleText());
        assertTrue(StoredChatMessageCodec.readCompressionMetadata(data).isEmpty());
    }
}
