package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

/** 方言策略：负责生成 EXPLAIN 语句和支持的能力判断。 */
public interface ExplainPlanDialect {

    String code();

    boolean supportsAnalyze();

    /**
     * @param analyze         是否生成 EXPLAIN ANALYZE（会真实执行只读查询）
     * @param requestedFormat 调用方期望的格式；不支持时可忽略并返回默认格式
     */
    String buildExplainSql(String sql, boolean analyze, ExplainPlanFormat requestedFormat);
}
