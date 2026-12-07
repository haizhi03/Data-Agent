package edu.zsc.ai.agent.tool.sql.model;

/**
 * 执行计划返回的物理格式。解析器按格式选择对应的 normalizer，
 * 而不是在一个分析器里堆 if/else。
 */
public enum ExplainPlanFormat {
    /** MySQL 默认的表格形式（id/select_type/table/type/key/rows/Extra）。 */
    TABULAR,
    /** MySQL EXPLAIN FORMAT=JSON 的单行 JSON。 */
    JSON,
    /** MySQL EXPLAIN FORMAT=TREE / EXPLAIN ANALYZE 的树形文本。 */
    TREE,
    /** DM 等返回的单列文本计划。 */
    TEXT,
    UNKNOWN
}
