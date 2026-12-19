package edu.zsc.ai.agent.tool.sql;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import edu.zsc.ai.agent.annotation.AgentTool;
import edu.zsc.ai.agent.tool.ToolDescriptionParam;
import edu.zsc.ai.agent.tool.error.AgentToolExecuteException;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanComparison;
import edu.zsc.ai.agent.tool.sql.plan.ExplainPlanComparator;
import edu.zsc.ai.agent.tool.sql.plan.ExplainPlanService;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

/**
 * 改写前后计划对比：两次只读 EXPLAIN，输出变化指标和 verdict。
 * 不执行原始/改写 SQL，只比较计划。
 */
@AgentTool
@Slf4j
@RequiredArgsConstructor
public class ExplainPlanCompareTool {

    private final ExplainPlanService explainPlanService;

    @Tool({
            "价值：对比原始 SQL 与改写 SQL 的真实执行计划，给出 improved/regressed/unchanged 判定和逐项证据。",
            "使用时机：用户接受或提出改写方案后，需要验证改写是否真的改善计划时。",
            "前置条件：originalSql 和 rewrittenSql 都必须是可 EXPLAIN 的语句，且不超过 8KB。",
            "结果：verdict、前后 summary、前后风险、逐表访问方式/索引/预估行数变化；不会执行任何 SQL。",
            "边界：只比较计划，不保证业务语义等价；语义等价仍需用户或测试确认。"
    })
    public ExplainPlanComparison compareExplainPlans(
            @P("当前会话范围内的连接 ID") Long connectionId,
            @P("当前会话范围内的数据库或 catalog 名称") String databaseName,
            @P(value = "当前会话范围内的 schema 名称；数据库类型不使用 schema 时省略", required = false) String schemaName,
            @P("原始 SQL。") String originalSql,
            @P("改写后的 SQL。") String rewrittenSql,
            @P(ToolDescriptionParam.UI_STEP_DESCRIPTION) String description) {
        if (StringUtils.isBlank(originalSql) || StringUtils.isBlank(rewrittenSql)) {
            throw AgentToolExecuteException.preconditionFailed(ToolNameEnum.COMPARE_EXPLAIN_PLANS,
                    "compareExplainPlans 需要原始 SQL 和改写 SQL 两条语句。");
        }

        AgentExplainPlanResult before = explainPlanService.explain(new ExplainPlanService.PlanRequest(
                connectionId, databaseName, schemaName, originalSql, false, false,
                null, ToolNameEnum.COMPARE_EXPLAIN_PLANS));
        AgentExplainPlanResult after = explainPlanService.explain(new ExplainPlanService.PlanRequest(
                connectionId, databaseName, schemaName, rewrittenSql, false, true,
                null, ToolNameEnum.COMPARE_EXPLAIN_PLANS));

        return ExplainPlanComparator.compare(before, after);
    }
}
