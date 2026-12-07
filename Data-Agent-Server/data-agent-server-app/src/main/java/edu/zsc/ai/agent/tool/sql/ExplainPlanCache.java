package edu.zsc.ai.agent.tool.sql;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.service.db.impl.SchemaVersionRegistry;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * 执行计划缓存：同一 SQL + 方言 + 范围 + 格式 + analyze 标记在 TTL 内复用结果。
 * schema 版本号由 {@link SchemaVersionRegistry} 在 DDL/统计信息变更或连接重开时推进。
 */
@Component
public class ExplainPlanCache {

    private static final Duration TTL = Duration.ofMinutes(10);
    private static final int MAX_ENTRIES = 512;

    private record Key(String sqlHash, String dialect, Long connectionId, String catalog, String schema,
                       long schemaVersion, boolean analyze, String format) {
    }

    private final Cache<Key, AgentExplainPlanResult> entries = Caffeine.newBuilder()
            .expireAfterWrite(TTL)
            .maximumSize(MAX_ENTRIES)
            .build();

    public static Duration ttl() {
        return TTL;
    }

    public Optional<AgentExplainPlanResult> get(String dialect, DbContext db, String sql,
                                                boolean analyze, ExplainPlanFormat format) {
        AgentExplainPlanResult cached = entries.getIfPresent(key(dialect, db, sql, analyze, format));
        return cached == null ? Optional.empty() : Optional.of(cached.toBuilder().cached(true).build());
    }

    public void put(String dialect, DbContext db, String sql, boolean analyze,
                    ExplainPlanFormat format, AgentExplainPlanResult result) {
        entries.put(key(dialect, db, sql, analyze, format), result.toBuilder().cached(false).build());
    }

    private Key key(String dialect, DbContext db, String sql, boolean analyze, ExplainPlanFormat format) {
        // 只做 trim，不做空白折叠：字符串字面量里的空白会影响语义。
        return new Key(sha256(sql == null ? "" : sql.trim()),
                dialect == null ? "" : dialect.toLowerCase(Locale.ROOT),
                db.connectionId(), db.catalog(), db.schema(),
                SchemaVersionRegistry.version(db.connectionId()),
                analyze,
                format == null ? "" : format.name());
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
