package edu.zsc.ai.agent.tool.sql;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import edu.zsc.ai.agent.annotation.AgentTool;
import edu.zsc.ai.agent.tool.ToolDescriptionParam;
import edu.zsc.ai.agent.tool.error.AgentToolExecuteException;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.IndexAdvisorResult;
import edu.zsc.ai.agent.tool.sql.model.NamedObjectDetail;
import edu.zsc.ai.agent.tool.sql.model.ObjectQueryItem;
import edu.zsc.ai.agent.tool.sql.plan.ExplainPlanService;
import edu.zsc.ai.agent.tool.sql.plan.IndexAdvisorService;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import edu.zsc.ai.domain.service.db.DiscoveryService;
import edu.zsc.ai.domain.service.db.impl.ActiveConnectionRegistry;
import edu.zsc.ai.plugin.capability.SqlIdentifierEscaper;
import edu.zsc.ai.plugin.capability.SqlValidator;
import edu.zsc.ai.plugin.manager.DefaultPluginManager;
import edu.zsc.ai.plugin.model.sql.SqlValidationResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 索引建议工具：拉取计划 + 表元数据，交给 IndexAdvisorService 生成候选索引。
 * 只返回 DDL 文本，绝不执行。
 */
@AgentTool
@Slf4j
@RequiredArgsConstructor
public class IndexAdvisorTool {

    private final ExplainPlanService explainPlanService;
    private final IndexAdvisorService indexAdvisorService;
    private final DiscoveryService discoveryService;

    @Tool({
            "价值：基于真实执行计划、SQL 条件与现有索引，给出候选索引 DDL 和理由。",
            "使用时机：用户询问为什么慢、如何加索引，或改写后仍存在全表扫描/join buffer/排序问题时。",
            "前置条件：sql 是 SELECT/INSERT/UPDATE/DELETE/MERGE，不超过 8KB；表必须有可读元数据。",
            "结果：每条建议包含表、列顺序、CREATE INDEX DDL、理由、预期收益、置信度和已有索引；DDL 仅建议，不会执行。",
            "边界：不要把它当执行工具；不要建议删除或重建现有索引，除非用户明确要求。"
    })
    public IndexAdvisorResult suggestIndexes(
            @P("当前会话范围内的连接 ID") Long connectionId,
            @P("当前会话范围内的数据库或 catalog 名称") String databaseName,
            @P(value = "当前会话范围内的 schema 名称；数据库类型不使用 schema 时省略", required = false) String schemaName,
            @P("要分析的单条 SQL，直接传入原始语句。") String sql,
            @P(ToolDescriptionParam.UI_STEP_DESCRIPTION) String description) {
        if (StringUtils.isBlank(sql)) {
            throw AgentToolExecuteException.preconditionFailed(ToolNameEnum.SUGGEST_INDEXES,
                    "suggestIndexes 需要一条待分析的 SQL。请传入原始语句后重试。");
        }

        AgentExplainPlanResult plan = explainPlanService.explain(new ExplainPlanService.PlanRequest(
                connectionId, databaseName, schemaName, sql, false, false,
                ExplainPlanFormat.JSON, ToolNameEnum.SUGGEST_INDEXES));

        ActiveConnectionRegistry.ActiveConnection active = ActiveConnectionRegistry
                .getAnyActiveConnection(connectionId)
                .orElseThrow(() -> AgentToolExecuteException.preconditionFailed(ToolNameEnum.SUGGEST_INDEXES,
                        "连接 " + connectionId + " 当前不可用，无法分析索引。"));

        SqlValidationResult validation = validate(sql, active.pluginId());
        List<String> tables = validation.tables();
        if (tables.isEmpty()) {
            return IndexAdvisorResult.builder()
                    .success(true)
                    .message("未能从 SQL 中解析出表，无法生成索引建议。")
                    .dialect(plan.getDialect())
                    .tables(List.of())
                    .suggestions(List.of())
                    .warnings(List.of("SQL 中没有识别到可分析的表。"))
                    .analyzedAt(java.time.Instant.now().toString())
                    .build();
        }

        boolean mysql = isMySql(active);
        List<ObjectQueryItem> items = tables.stream()
                .map(table -> toObjectItem(table, connectionId, databaseName, schemaName, mysql))
                .toList();
        List<NamedObjectDetail> details = discoveryService.getObjectDetails(items);

        List<String> warnings = new ArrayList<>();
        List<IndexAdvisorService.TableMeta> metas = new ArrayList<>();
        for (NamedObjectDetail detail : details) {
            if (detail == null) {
                continue;
            }
            if (!detail.success()) {
                warnings.add("表 " + detail.objectName() + " 元数据不可用："
                        + StringUtils.defaultIfBlank(detail.error(), "未知错误"));
                continue;
            }
            metas.add(new IndexAdvisorService.TableMeta(
                    detail.objectName(),
                    qualifiedName(detail.databaseName(), detail.schemaName(), detail.objectName()),
                    detail.rowCount(),
                    detail.indexes(),
                    detail.ddl()));
        }

        if (plan.getFormat() == ExplainPlanFormat.TEXT) {
            warnings.add("当前数据库返回文本计划，谓词列识别为保守推断；建议结合表结构人工确认。");
        }

        SqlIdentifierEscaper escaper = DefaultPluginManager.getInstance()
                .getSqlIdentifierEscaperByPluginId(active.pluginId());
        IndexAdvisorResult result = indexAdvisorService.suggest(new IndexAdvisorService.SuggestRequest(
                plan.getDialect(), plan.getFormat(), plan.getSteps(), validation.columns(),
                validation.aliases(), metas, escaper));
        return result.toBuilder()
                .dialect(plan.getDialect())
                .warnings(merge(warnings, result.getWarnings()))
                .build();
    }

    private SqlValidationResult validate(String sql, String pluginId) {
        SqlValidator validator = SqlValidatorSupport.require(pluginId, ToolNameEnum.SUGGEST_INDEXES,
                "当前数据库类型不支持 SQL 校验，无法生成索引建议。");
        SqlValidationResult validation = validator.validate(sql);
        if (!validation.valid()) {
            throw AgentToolExecuteException.preconditionFailed(ToolNameEnum.SUGGEST_INDEXES,
                    "SQL 校验未通过，无法生成索引建议。请先修正语法后重试。");
        }
        return validation;
    }

    /**
     * A validated SQL may reference another database/schema (e.g. {@code analytics.events}),
     * so metadata and DDL must target the qualified table instead of the session database.
     */
    private static ObjectQueryItem toObjectItem(String table, Long connectionId, String databaseName,
                                                String schemaName, boolean mysql) {
        String cleaned = table.replace("`", "").replace("\"", "").trim();
        String[] parts = cleaned.split("\\.");
        String catalog = databaseName;
        String schema = schemaName;
        String name = cleaned;
        if (parts.length == 3) {
            catalog = parts[0].trim();
            schema = parts[1].trim();
            name = parts[2].trim();
        } else if (parts.length == 2) {
            if (mysql) {
                catalog = parts[0].trim();
            } else {
                schema = parts[0].trim();
            }
            name = parts[1].trim();
        }
        return new ObjectQueryItem("TABLE", name, connectionId, catalog, schema);
    }

    private static boolean isMySql(ActiveConnectionRegistry.ActiveConnection active) {
        String dbType = active.dbType();
        String pluginId = active.pluginId();
        return (dbType != null && dbType.toLowerCase(java.util.Locale.ROOT).contains("mysql"))
                || (pluginId != null && pluginId.toLowerCase(java.util.Locale.ROOT).contains("mysql"));
    }

    private static String qualifiedName(String databaseName, String schemaName, String tableName) {
        return java.util.stream.Stream.of(databaseName, schemaName, tableName)
                .filter(StringUtils::isNotBlank)
                .reduce((left, right) -> left + "." + right)
                .orElse(StringUtils.defaultString(tableName));
    }

    private static List<String> merge(List<String> left, List<String> right) {
        Set<String> merged = new LinkedHashSet<>();
        if (left != null) {
            merged.addAll(left);
        }
        if (right != null) {
            merged.addAll(right);
        }
        return List.copyOf(merged);
    }
}
