package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

/** MySQL：支持 DML 的 EXPLAIN 及 FORMAT=JSON/TREE。 */
public final class MySqlExplainPlanDialect implements ExplainPlanDialect {

    public static final MySqlExplainPlanDialect INSTANCE = new MySqlExplainPlanDialect();

    private MySqlExplainPlanDialect() {
    }

    @Override
    public String code() {
        return "mysql";
    }

    @Override
    public String buildExplainSql(String sql, ExplainPlanFormat requestedFormat) {
        if (requestedFormat == ExplainPlanFormat.JSON) {
            return "EXPLAIN FORMAT=JSON " + sql;
        }
        if (requestedFormat == ExplainPlanFormat.TREE) {
            return "EXPLAIN FORMAT=TREE " + sql;
        }
        return "EXPLAIN " + sql;
    }
}
