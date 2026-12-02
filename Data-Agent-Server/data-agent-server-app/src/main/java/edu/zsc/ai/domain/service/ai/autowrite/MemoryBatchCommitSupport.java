package edu.zsc.ai.domain.service.ai.autowrite;

import edu.zsc.ai.common.enums.ai.MessageStatusEnum;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.service.ai.model.MemoryBatchCommit;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Called only inside the memory mutation transaction, under its conversation write lock. */
@RequiredArgsConstructor
public final class MemoryBatchCommitSupport {
    private final JdbcTemplate jdbc;

    public void verify(MemoryBatchCommit batch, Long userId, Long conversationId) {
        BusinessException.assertTrue(TransactionSynchronizationManager.isActualTransactionActive(), "Batch commit requires a transaction");
        BusinessException.assertNotNull(batch.cursorId(), "Batch cursor is required");
        var cursor = jdbc.queryForList("SELECT last_processed_message_id FROM ai_conversation_memory_cursor "
                + "WHERE id = ? AND user_id = ? AND conversation_id = ? FOR UPDATE", batch.cursorId(), userId, conversationId);
        BusinessException.assertTrue(cursor.size() == 1, "Memory cursor disappeared");
        Object actual = cursor.get(0).get("last_processed_message_id");
        Long actualId = actual == null ? null : ((Number) actual).longValue();
        BusinessException.assertTrue(Objects.equals(actualId, batch.expectedCursorMessageId()), "Memory cursor changed");
        var sources = jdbc.query("SELECT id, role, data FROM ai_stored_chat_message WHERE conversation_id = ? "
                        + "AND status <> ? AND role <> 'SYSTEM' AND id > ? AND id <= ? ORDER BY id",
                (rs, row) -> StoredChatMessage.builder().id(rs.getLong("id")).role(rs.getString("role"))
                        .data(rs.getString("data")).build(), conversationId, MessageStatusEnum.DELETED.getCode(),
                actualId == null ? 0L : actualId, batch.processedUpTo());
        BusinessException.assertTrue(!sources.isEmpty() && Objects.equals(batch.sourceHash(), MemoryBatchCommit.hash(sources)),
                "Memory source evidence changed; cursor retained");
        Long tail = jdbc.queryForObject("SELECT max(id) FROM ai_stored_chat_message WHERE conversation_id = ? "
                + "AND status <> ? AND role <> 'SYSTEM'", Long.class, conversationId, MessageStatusEnum.DELETED.getCode());
        BusinessException.assertTrue(Objects.equals(tail, batch.observedTailMessageId()), "New messages arrived; stale memory rejected");
        Long manual = jdbc.queryForObject("SELECT count(*) FROM ai_memory WHERE user_id = ? AND conversation_id = ? "
                + "AND source_type = 'MANUAL' AND updated_at > ?", Long.class, userId, conversationId, batch.startedAt());
        BusinessException.assertTrue(manual != null && manual == 0, "Manual memory changed; cursor retained");
    }

    public void advance(MemoryBatchCommit batch) {
        int updated = jdbc.update("UPDATE ai_conversation_memory_cursor SET last_processed_message_id = ?, "
                + "last_processed_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                batch.processedUpTo(), batch.cursorId());
        BusinessException.assertTrue(updated == 1, "Memory cursor commit failed");
    }
}
