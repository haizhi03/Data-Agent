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
            "边界：工具只生成普通 EXPLAIN 计划，原始语句不会执行，也不会获取实际耗时或实际行数。",
            "刷新：用户要求重新获取、或怀疑建索引/改表后计划已变时，把 refresh 设为 true 跳过缓存。"
    })
    public AgentExplainPlanResult explainPlan(
            @P("当前会话范围内的连接 ID") Long connectionId,
            @P("当前会话范围内的数据库或 catalog 名称") String databaseName,
            @P(value = "当前会话范围内的 schema 名称；数据库类型不使用 schema 时省略", required = false) String schemaName,
            @P("要解释的单条 SQL，直接传入原始语句，不要自己加 EXPLAIN。") String sql,
            @P(value = "是否忽略缓存重新生成执行计划；默认 false", required = false) Boolean refresh,
            @P(ToolDescriptionParam.UI_STEP_DESCRIPTION) String description) {
        return explainPlanService.explain(new ExplainPlanService.PlanRequest(
                connectionId,
                databaseName,
                schemaName,
                sql,
                Boolean.TRUE.equals(refresh),
                null,
                ToolNameEnum.EXPLAIN_PLAN
        ));
    }
}
