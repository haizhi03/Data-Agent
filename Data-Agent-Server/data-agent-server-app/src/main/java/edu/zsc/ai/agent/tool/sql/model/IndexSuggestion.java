package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 一条候选索引建议。只给出 DDL 文本，绝不执行。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IndexSuggestion {

    private String table;

    /** 建议的索引列，按等值/连接列在前、范围/排序列在后的顺序。 */
    private List<String> columns;

    /** 可执行的 CREATE INDEX 文本；仅作为建议，不自动执行。 */
    private String ddl;

    private String reason;

    private String expectedBenefit;

    /** HIGH：来自结构化计划条件；MEDIUM：来自表格计划；LOW：来自文本计划/列名推断。 */
    private String confidence;

    /** 该表已有索引的摘要，便于模型判断是否重复。 */
    private List<String> existingIndexes;

    private String caution;
}
