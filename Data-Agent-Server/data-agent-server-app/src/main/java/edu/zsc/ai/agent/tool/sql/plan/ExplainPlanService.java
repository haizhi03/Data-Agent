package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.guard.ExplainModeReadOnlyGuard;
import edu.zsc.ai.agent.tool.error.AgentToolExecuteException;
import edu.zsc.ai.agent.tool.sql.ExplainPlanAnalyzer;
import edu.zsc.ai.agent.tool.sql.ExplainPlanCache;
import edu.zsc.ai.agent.tool.sql.SqlValidatorSupport;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import edu.zsc.ai.domain.model.context.DbContext;
import edu.zsc.ai.domain.model.dto.response.db.ExecuteSqlColumn;
import edu.zsc.ai.domain.model.dto.response.db.ExecuteSqlResponse;
import edu.zsc.ai.domain.model.dto.response.db.ExecuteSqlResultSet;
import edu.zsc.ai.domain.service.db.ConnectionAccessService;
import edu.zsc.ai.domain.service.db.ConnectionService;
import edu.zsc.ai.domain.service.db.SqlExecutionService;
import edu.zsc.ai.domain.service.db.SqlExecutionOptions;
import edu.zsc.ai.domain.service.db.impl.ActiveConnectionRegistry;
import edu.zsc.ai.plugin.capability.SqlValidator;
import edu.zsc.ai.plugin.model.sql.SqlType;
import edu.zsc.ai.plugin.model.sql.SqlValidationResult;
import edu.zsc.ai.plugin.model.transaction.BatchMode;
import edu.zsc.ai.util.SqlScriptSplitter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 执行计划查询服务：连接/权限/单语句校验/缓存/执行/分析都在这里完成。
 * ExplainPlanTool、IndexAdvisorTool、ExplainPlanCompareTool 只做参数校验和结果包装，
 * 避免多个工具重复实现 EXPLAIN 链路。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExplainPlanService {

    static final int MAX_SQL_CHARS = 8 * 1024;
    /** EXPLAIN 本身很轻，但也要防止异常计划拖住连接。 */
    private static final int EXPLAIN_TIMEOUT_MS = 10_000;
    /** EXPLAIN ANALYZE 会真实执行查询，给更宽但仍然有界的时间。 */
    private static final int EXPLAIN_ANALYZE_TIMEOUT_MS = 30_000;
    private static final int SQL_PREVIEW_CHARS = 120;
    private static final Pattern LEADING_TRIVIA = Pattern.compile(
            "(?s)^\\s*(?:/\\*.*?\\*/\\s*|--[^\\n]*\\n\\s*)*");
    private static final Pattern EXPLAIN_ANALYZE = Pattern.compile(
            "(?is)^EXPLAIN\\s+(?:/\\*.*?\\*/\\s*)*ANALYZE\\b");

    private final SqlExecutionService sqlExecutionService;
    private final ConnectionAccessService connectionAccessService;
    private final ConnectionService connectionService;
    private final ExplainPlanCache explainPlanCache;

    public record PlanRequest(Long connectionId,
                              String databaseName,
                              String schemaName,
                              String sql,
                              boolean analyze,
                              boolean refresh,
                              ExplainPlanFormat preferredFormat,
                              ToolNameEnum toolName) {
    }

    public AgentExplainPlanResult explain(PlanRequest request) {
        ToolNameEnum tool = request.toolName();
        String sql = normalizedSql(request.sql(), tool);
        Long connectionId = requireConnection(request.connectionId(), tool);

        connectionAccessService.assertReadable(connectionId);
        DbContext db = new DbContext(connectionId, request.databaseName(), request.schemaName());
        openConnection(db, tool);

        ActiveConnectionRegistry.ActiveConnection active = ActiveConnectionRegistry
                .getAnyActiveConnection(connectionId)
                .orElseThrow(() -> AgentToolExecuteException.preconditionFailed(tool,
                        "连接 " + connectionId + " 当前不可用，无法生成执行计划。请先确认连接已打开。"));

        // EXPLAIN 串接在原始 SQL 前面执行；若输入里拼了多条语句，第二条可能绕过校验真正执行。
        assertSingleStatement(sql, active.dbType(), tool);

        SqlType sqlType = classify(sql, active.pluginId(), tool);
        boolean alreadyExplain = sqlType == SqlType.EXPLAIN;
        validateStatementType(sql, sqlType, alreadyExplain, request.analyze(), tool, isMySql(active.dbType()));

        ExplainPlanDialect dialect = ExplainPlanDialects.resolve(active.dbType(), active.pluginId());
        if (request.analyze() && !dialect.supportsAnalyze()) {
            throw AgentToolExecuteException.preconditionFailed(tool,
                    "当前数据库类型 " + dialect.code() + " 不支持 EXPLAIN ANALYZE；请改用普通执行计划。");
        }

        String planSql = alreadyExplain
                ? sql
                : dialect.buildExplainSql(sql, request.analyze(), request.preferredFormat());

        if (!request.refresh()) {
            var cached = explainPlanCache.get(dialect.code(), db, sql,
                    request.analyze(), request.preferredFormat());
            if (cached.isPresent()) {
                log.info("[ExplainPlan] cache hit, connectionId={}, dialect={}, analyze={}",
                        connectionId, dialect.code(), request.analyze());
                return cached.get();
            }
        }

        ExecuteSqlResponse response = execute(db, planSql, tool, request.analyze());
        if (!response.isSuccess() && canFallbackFormat(request)) {
            log.info("[ExplainPlan] {} plan failed, falling back to default format: {}",
                    request.preferredFormat(), response.getErrorMessage());
            response = execute(db, dialect.buildExplainSql(sql, false, null), tool, false);
        }
        if (!response.isSuccess()) {
            String error = StringUtils.defaultIfBlank(response.getErrorMessage(), "未知数据库错误");
            throw AgentToolExecuteException.executionFailed(tool,
                    "获取执行计划失败：" + error + "。请确认 SQL 语法、对象权限与方言后重试。",
                    error, false, null);
        }

        List<String> columns = resolveColumns(response);
        List<List<Object>> rows = resolveRows(response);
        ExplainPlanAnalyzer.TruncatedPlan truncated = ExplainPlanAnalyzer.truncate(rows);
        ExplainPlanFormat detected = PlanFormatDetector.detect(columns, rows);
        // JSON 是一整行字符串，按字符截断会破坏 JSON；先完整解析，再把原始行从模型结果中移除。
        List<List<Object>> analysisRows = detected == ExplainPlanFormat.JSON ? rows : truncated.rows();
        AgentExplainPlanResult result = ExplainPlanAnalyzer.analyze(
                detected, columns, analysisRows, StringUtils.defaultIfBlank(active.dbType(), dialect.code()),
                request.analyze(), detected != ExplainPlanFormat.JSON && truncated.truncated(),
                PlanNormalizerSupport.truncate(sql, SQL_PREVIEW_CHARS));
        if (detected == ExplainPlanFormat.JSON) {
            if (result.getFormat() == ExplainPlanFormat.JSON) {
                result.setColumns(List.of());
                result.setRows(List.of());
            } else {
                result.setRows(truncated.rows());
                result.setTruncated(truncated.truncated());
            }
        }

        Instant now = Instant.now();
        result.setExplainedAt(now.toString());
        result.setExpiresAt(now.plus(ExplainPlanCache.ttl()).toString());
        explainPlanCache.put(dialect.code(), db, sql, request.analyze(), request.preferredFormat(), result);

        log.info("[ExplainPlan] done, connectionId={}, dialect={}, format={}, steps={}, risks={}",
                connectionId, dialect.code(), result.getFormat(),
                result.getSteps() == null ? 0 : result.getSteps().size(),
                result.getRisks() == null ? 0 : result.getRisks().size());
        return result;
    }

    private void validateStatementType(String sql, SqlType sqlType, boolean alreadyExplain,
                                       boolean analyze, ToolNameEnum tool, boolean mysql) {
        if (alreadyExplain) {
            if (containsExplainAnalyze(sql) || analyze) {
                throw AgentToolExecuteException.preconditionFailed(tool,
                        "请传入原始 SELECT，由系统生成 EXPLAIN/EXPLAIN ANALYZE，不要自己拼接 EXPLAIN。"
                                + "需要 EXPLAIN ANALYZE 时，请把 analyze 设为 true。");
            }
            return;
        }
        if (analyze) {
            if (sqlType != SqlType.SELECT) {
                throw AgentToolExecuteException.preconditionFailed(tool,
                        "EXPLAIN ANALYZE 只接受 SELECT（只读）语句，当前语句类型为 " + sqlType + "。");
            }
            ExplainModeReadOnlyGuard.assertAllowed(List.of(sql), tool, mysql);
            return;
        }
        if (sqlType != SqlType.SELECT && sqlType != SqlType.INSERT && sqlType != SqlType.UPDATE
                && sqlType != SqlType.DELETE && sqlType != SqlType.MERGE) {
            throw AgentToolExecuteException.preconditionFailed(tool,
                    tool.getToolName() + " 只接受 SELECT/INSERT/UPDATE/DELETE/MERGE 或 EXPLAIN 语句，当前语句类型为 "
                            + sqlType + "。DDL 不在解释模式的范围内。");
        }
    }

    private boolean canFallbackFormat(PlanRequest request) {
        return !request.analyze()
                && (request.preferredFormat() == ExplainPlanFormat.JSON
                || request.preferredFormat() == ExplainPlanFormat.TREE);
    }

    private ExecuteSqlResponse execute(DbContext db, String planSql, ToolNameEnum tool, boolean analyze) {
        try {
            // EXPLAIN ANALYZE really runs the query, so give it a wider but still bounded budget.
            SqlExecutionOptions options = new SqlExecutionOptions(
                    analyze ? EXPLAIN_ANALYZE_TIMEOUT_MS : EXPLAIN_TIMEOUT_MS, null, null);
            List<ExecuteSqlResponse> responses = sqlExecutionService.executeBatchSql(
                    db, List.of(planSql), BatchMode.STEPWISE, options);
            ExecuteSqlResponse response = responses == null || responses.isEmpty() ? null : responses.get(0);
            if (response == null) {
                throw AgentToolExecuteException.executionFailed(tool,
                        "数据库未返回执行计划，请稍后重试或改用只读查询验证。",
                        "empty explain response", true, null);
            }
            return response;
        } catch (AgentToolExecuteException e) {
            throw e;
        } catch (RuntimeException e) {
            throw AgentToolExecuteException.executionFailed(tool,
                    "获取执行计划失败：" + StringUtils.defaultIfBlank(e.getMessage(), "未知错误")
                            + "。请确认 SQL 语法、对象权限与方言后重试。",
                    "explain execution failed", true, e);
        }
    }

    private void openConnection(DbContext db, ToolNameEnum tool) {
        try {
            connectionService.openConnection(db);
        } catch (RuntimeException e) {
            throw AgentToolExecuteException.executionFailed(tool,
                    "无法打开连接：" + StringUtils.defaultIfBlank(e.getMessage(), "未知错误")
                            + "。请确认连接配置与网络后重试。",
                    "open connection failed", true, e);
        }
    }

    /** 执行计划工具一次只处理一条语句：多语句既无法正确 EXPLAIN，也可能在串接后被执行。 */
    private static void assertSingleStatement(String sql, String dbType, ToolNameEnum tool) {
        List<String> statements = SqlScriptSplitter.split(sql, isMySql(dbType));
        if (statements.size() == 1) {
            return;
        }
        String reason = statements.isEmpty()
                ? "没有识别到可分析的 SQL 语句。"
                : "当前包含 " + statements.size() + " 条语句。";
        throw AgentToolExecuteException.preconditionFailed(tool,
                tool.getToolName() + " 一次只能分析一条 SQL，" + reason + "请只传入目标语句后重试。");
    }

    private static boolean isMySql(String dbType) {
        return dbType != null && dbType.toLowerCase(Locale.ROOT).contains("mysql");
    }

    private SqlType classify(String sql, String pluginId, ToolNameEnum tool) {
        SqlValidator validator = SqlValidatorSupport.require(pluginId, tool,
                "当前数据库类型不支持 SQL 校验，无法生成执行计划。");
        SqlValidationResult validation = validator.validate(sql);
        if (!validation.valid()) {
            throw AgentToolExecuteException.preconditionFailed(tool,
                    "SQL 校验未通过，无法生成执行计划。请先修正语法后重试。");
        }
        return validation.sqlType();
    }

    private static String normalizedSql(String sql, ToolNameEnum tool) {
        if (StringUtils.isBlank(sql)) {
            throw AgentToolExecuteException.preconditionFailed(tool,
                    tool.getToolName() + " 需要一条待分析的 SQL。请传入原始 SELECT/UPDATE 等语句后重试。");
        }
        String normalized = stripTrailingSemicolon(sql.trim());
        if (normalized.length() > MAX_SQL_CHARS) {
            throw AgentToolExecuteException.preconditionFailed(tool,
                    tool.getToolName() + " 只处理 8KB 以内的 SQL。请只传入核心片段（SELECT/WHERE/JOIN/ORDER BY）后重试。");
        }
        return normalized;
    }

    private static Long requireConnection(Long connectionId, ToolNameEnum tool) {
        if (connectionId == null) {
            throw AgentToolExecuteException.preconditionFailed(tool, "必须提供当前会话范围内的 connectionId。");
        }
        return connectionId;
    }

    private static boolean containsExplainAnalyze(String sql) {
        String withoutLeadingTrivia = LEADING_TRIVIA.matcher(sql).replaceFirst("");
        return EXPLAIN_ANALYZE.matcher(withoutLeadingTrivia).find();
    }

    private static List<String> resolveColumns(ExecuteSqlResponse response) {
        ExecuteSqlResultSet resultSet = response.getResultSet();
        if (resultSet != null && resultSet.getColumns() != null) {
            return resultSet.getColumns().stream()
                    .filter(Objects::nonNull)
                    .map(ExecuteSqlColumn::getName)
                    .toList();
        }
        return response.getHeaders() == null ? List.of() : response.getHeaders();
    }

    private static List<List<Object>> resolveRows(ExecuteSqlResponse response) {
        ExecuteSqlResultSet resultSet = response.getResultSet();
        if (resultSet != null && resultSet.getRows() != null) {
            return resultSet.getRows();
        }
        return response.getRows() == null ? List.of() : response.getRows();
    }

    private static String stripTrailingSemicolon(String sql) {
        String value = sql;
        while (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        return value;
    }
}
