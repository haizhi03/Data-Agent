package edu.zsc.ai.domain.service.ai.recall;

import dev.langchain4j.data.embedding.Embedding;
import java.util.*;
import java.util.function.Supplier;

/** Request-local embedding memo; never shared between users or retained after recall. */
public final class MemoryRecallExecution implements AutoCloseable {
    private static final ThreadLocal<MemoryRecallExecution> CURRENT = new ThreadLocal<>();
    private final MemoryRecallExecution previous;
    private final Map<String, Optional<Embedding>> embeddings = new HashMap<>();
    private final long deadline;

    private MemoryRecallExecution(long timeoutMillis) {
        previous = CURRENT.get();
        deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        CURRENT.set(this);
    }

    public static MemoryRecallExecution open(long timeoutMillis) { return new MemoryRecallExecution(timeoutMillis); }

    public static Embedding embedding(String query, Supplier<Embedding> loader) {
        var scope = CURRENT.get();
        if (scope == null) return loader.get();
        if (System.nanoTime() >= scope.deadline || Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Memory recall deadline exceeded");
        }
        Optional<Embedding> value = scope.embeddings.get(query);
        if (value == null) {
            try {
                value = Optional.ofNullable(loader.get());
            } catch (RuntimeException error) {
                scope.embeddings.put(query, Optional.empty());
                throw error;
            }
            scope.embeddings.put(query, value);
        }
        return value.orElseThrow(() -> new IllegalStateException("Embedding unavailable in this recall"));
    }

    @Override public void close() {
        embeddings.clear();
        if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
    }
}
