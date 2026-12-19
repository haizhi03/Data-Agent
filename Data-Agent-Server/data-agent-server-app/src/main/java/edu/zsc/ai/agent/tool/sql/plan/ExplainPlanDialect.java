package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

/** 方言策略：负责生成普通 EXPLAIN 语句。 */
public interface ExplainPlanDialect {

    String code();

    /**
     * @param requestedFormat 调用方期望的格式；不支持时可忽略并返回默认格式
     */
    String buildExplainSql(String sql, ExplainPlanFormat requestedFormat);
}
