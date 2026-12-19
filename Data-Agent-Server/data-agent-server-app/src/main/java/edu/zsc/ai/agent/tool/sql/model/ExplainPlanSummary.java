package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 执行计划的聚合摘要，供模型快速引用、供 UI 展示头部指标。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExplainPlanSummary {

    private int stepCount;

    private int fullScanCount;

    private int noIndexCount;

    private int filesortCount;

    private int temporaryTableCount;

    /** Null when the plan provides no row estimates. */
    private Long maxEstimatedRows;

    private Long totalEstimatedRows;

    private List<String> usedIndexes;

    private int riskCount;
}
