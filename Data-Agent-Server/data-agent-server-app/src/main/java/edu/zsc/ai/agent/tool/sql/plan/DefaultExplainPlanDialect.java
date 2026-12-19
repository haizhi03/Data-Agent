package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

/** 未知方言：使用标准 EXPLAIN，按返回内容自动识别格式。 */
public final class DefaultExplainPlanDialect implements ExplainPlanDialect {

    public static final DefaultExplainPlanDialect INSTANCE = new DefaultExplainPlanDialect();

    private DefaultExplainPlanDialect() {
    }

    @Override
    public String code() {
        return "default";
    }

    @Override
    public boolean supportsAnalyze() {
        return false;
    }

    @Override
    public String buildExplainSql(String sql, boolean analyze, ExplainPlanFormat requestedFormat) {
        return "EXPLAIN " + sql;
    }
}
