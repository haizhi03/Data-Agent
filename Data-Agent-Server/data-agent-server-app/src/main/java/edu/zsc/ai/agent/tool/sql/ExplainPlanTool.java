package edu.zsc.ai.agent.tool.sql;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import edu.zsc.ai.agent.annotation.AgentTool;
import edu.zsc.ai.agent.tool.ToolDescriptionParam;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.plan.ExplainPlanService;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 只读执行计划工具：委托 ExplainPlanService 完成校验、执行与结构化分析。
 * 工具本身只负责参数契约，避免把 EXPLAIN 链路复制到多个工具。
 */
@AgentTool
@Slf4j
@RequiredArgsConstructor
public class ExplainPlanTool {

    private final ExplainPlanService explainPlanService;

    @Tool({
            "价值：获取一条 SQL 的真实执行计划，并返回后端判定好的性能风险与结构化步骤。",
            "使用时机：需要基于执行计划解释访问路径、索引使用或性能问题时。",
            "前置条件：sql 可以是 SELECT/INSERT/UPDATE/DELETE/MERGE，不能是 DDL；不超过 8KB；不要自己加 EXPLAIN。",
            "结果：steps（归一化节点）、summary（全表扫描/最大行数/使用索引）、risks（含 evidence/confidence）、原始计划行与缓存/截断标记。",
            "边界：普通 EXPLAIN 不会执行 SQL；analyze=true 会在数据库上真实执行这条只读 SELECT，可能持续数十秒。",
            "同意要求：默认 analyze=false；只有用户明确要求实际耗时或实际行数时才能传 analyze=true，且必须先向用户确认这条 SQL 会被真实执行。",
            "刷新：用户要求重新获取、或怀疑建索引/改表后计划已变时，把 refresh 设为 true 跳过缓存。"
    })
    public AgentExplainPlanResult explainPlan(
            @P("当前会话范围内的连接 ID") Long connectionId,
            @P("当前会话范围内的数据库或 catalog 名称") String databaseName,
            @P(value = "当前会话范围内的 schema 名称；数据库类型不使用 schema 时省略", required = false) String schemaName,
            @P("要解释的单条 SQL，直接传入原始语句，不要自己加 EXPLAIN。") String sql,
            @P(value = "是否使用 EXPLAIN ANALYZE 获取实际执行数据；默认 false，会真实执行只读 SELECT", required = false) Boolean analyze,
            @P(value = "是否忽略缓存重新生成执行计划；默认 false", required = false) Boolean refresh,
            @P(ToolDescriptionParam.UI_STEP_DESCRIPTION) String description) {
        return explainPlanService.explain(new ExplainPlanService.PlanRequest(
                connectionId,
                databaseName,
                schemaName,
                sql,
                Boolean.TRUE.equals(analyze),
                Boolean.TRUE.equals(refresh),
                null,
                ToolNameEnum.EXPLAIN_PLAN
        ));
    }
}
