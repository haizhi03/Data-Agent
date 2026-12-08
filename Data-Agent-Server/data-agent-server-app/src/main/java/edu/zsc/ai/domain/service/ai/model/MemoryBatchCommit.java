package edu.zsc.ai.domain.service.ai.model;

import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

/** Optimistic preconditions for committing one contiguous evidence batch with its cursor. */
public record MemoryBatchCommit(Long cursorId, Long expectedCursorMessageId, Long processedUpTo,
                                Long observedTailMessageId, String sourceHash, LocalDateTime startedAt) {
    public static String hash(List<StoredChatMessage> messages) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (var message : messages) {
                for (String value : List.of(String.valueOf(message.getId()), message.getRole(), message.getData())) {
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                    digest.update(bytes);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
