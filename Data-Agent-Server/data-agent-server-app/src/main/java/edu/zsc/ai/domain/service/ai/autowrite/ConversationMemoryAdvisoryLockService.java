package edu.zsc.ai.domain.service.ai.autowrite;

import edu.zsc.ai.config.ai.MemoryProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Excludes duplicate background workers without taking the foreground conversation lock.
 * Negative session lock IDs are reserved for extraction; message writes use positive IDs.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationMemoryAdvisoryLockService {

    private final JdbcTemplate jdbcTemplate;
    private final MemoryProperties memoryProperties;

    /**
     * @return false if the lock could not be acquired (another worker holds it)
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean tryRunWithConversationLock(Long conversationId, Runnable runnable) {
        if (!memoryProperties.getAutowrite().isAdvisoryLockEnabled()) {
            runnable.run();
            return true;
        }
        if (conversationId == null || conversationId <= 0) throw new IllegalArgumentException("Invalid conversation ID");
        long taskLockId = -conversationId;
        try (Connection connection = Objects.requireNonNull(jdbcTemplate.getDataSource()).getConnection()) {
            if (!connection.getAutoCommit()) connection.setAutoCommit(true);
            try (PreparedStatement statement = connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
                statement.setLong(1, taskLockId);
                try (var result = statement.executeQuery()) {
                    if (!result.next() || !result.getBoolean(1)) {
                        log.info("[MemAutoWrite] Worker lock busy, skipping extraction: conversationId={}", conversationId);
                        return false;
                    }
                }
            }
            Throwable failure = null;
            try {
                runnable.run();
                return true;
            } catch (RuntimeException | Error error) {
                failure = error;
                throw error;
            } finally {
                releaseWorkerLock(connection, taskLockId, failure);
            }
        } catch (SQLException error) {
            throw new IllegalStateException("Failed to coordinate background memory extraction", error);
        }
    }

    private void releaseWorkerLock(Connection connection, long lockId, Throwable failure) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            statement.setLong(1, lockId);
            statement.execute();
        } catch (SQLException error) {
            // A pooled connection must never be returned while it still owns a session lock.
            try { connection.abort(Runnable::run); } catch (SQLException abortError) { error.addSuppressed(abortError); }
            if (failure != null) failure.addSuppressed(error);
            else throw error;
        }
    }
}
