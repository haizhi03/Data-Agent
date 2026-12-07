package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

/** MySQL：支持 DML 的 EXPLAIN、FORMAT=JSON/TREE，以及 EXPLAIN ANALYZE。 */
public final class MySqlExplainPlanDialect implements ExplainPlanDialect {

    public static final MySqlExplainPlanDialect INSTANCE = new MySqlExplainPlanDialect();

    private MySqlExplainPlanDialect() {
    }

    @Override
    public String code() {
        return "mysql";
    }

    @Override
    public boolean supportsAnalyze() {
        return true;
    }

    @Override
    public String buildExplainSql(String sql, boolean analyze, ExplainPlanFormat requestedFormat) {
        if (analyze) {
            return "EXPLAIN ANALYZE " + sql;
        }
        if (requestedFormat == ExplainPlanFormat.JSON) {
            return "EXPLAIN FORMAT=JSON " + sql;
        }
        if (requestedFormat == ExplainPlanFormat.TREE) {
            return "EXPLAIN FORMAT=TREE " + sql;
        }
        return "EXPLAIN " + sql;
    }
}
