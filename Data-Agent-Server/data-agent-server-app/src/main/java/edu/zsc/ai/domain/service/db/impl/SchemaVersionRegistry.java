package edu.zsc.ai.domain.service.db.impl;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 每个连接一个 schema 版本号：DDL/统计信息变更或连接重开时自增，读缓存时带进 key，
 * 让依赖 schema 的缓存（如执行计划）自然失效，而不必到处手动清理。
 */
public final class SchemaVersionRegistry {

    private static final Map<Long, AtomicLong> VERSIONS = new ConcurrentHashMap<>();

    private SchemaVersionRegistry() {
    }

    public static long version(Long connectionId) {
        if (connectionId == null) {
            return 0L;
        }
        AtomicLong counter = VERSIONS.get(connectionId);
        return counter == null ? 0L : counter.get();
    }

    public static void bump(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        VERSIONS.computeIfAbsent(connectionId, key -> new AtomicLong()).incrementAndGet();
    }
}
