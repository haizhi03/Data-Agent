package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

/**
 * DM：EXPLAIN 由 DM 插件在执行层拦截并调用驱动 getExplainInfo；
 * 计划是文本，不支持 JSON/TREE/ANALYZE。
 */
public final class DmExplainPlanDialect implements ExplainPlanDialect {

    public static final DmExplainPlanDialect INSTANCE = new DmExplainPlanDialect();

    private DmExplainPlanDialect() {
    }

    @Override
    public String code() {
        return "dm";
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
