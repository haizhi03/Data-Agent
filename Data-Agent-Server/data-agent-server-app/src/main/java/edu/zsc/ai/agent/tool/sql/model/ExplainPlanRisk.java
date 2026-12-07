package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Agent 侧的单条执行计划风险，由后端基于计划行判定，避免模型自行猜测。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExplainPlanRisk {

    /** FULL_TABLE_SCAN / NO_INDEX / FILESORT / TEMPORARY_TABLE / JOIN_BUFFER / RANGE_CHECK / LOW_FILTERED / LARGE_ROW_ESTIMATE */
    private String code;

    /** HIGH / MEDIUM / LOW */
    private String severity;

    private String detail;

    /** 触发该风险的直接计划证据，例如 "type=ALL" 或 "Extra=Using filesort"。 */
    private String evidence;

    /** HIGH：来自结构化计划字段；MEDIUM：阈值判断；LOW：文本计划关键字推断。 */
    private String confidence;

    /** 0-based plan row this risk belongs to; null for text plans. */
    private Integer rowIndex;
}
