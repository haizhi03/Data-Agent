package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 改写前后执行计划对比结果。 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ExplainPlanComparison {

    private boolean success;

    private String message;

    private String dialect;

    /** IMPROVED / REGRESSED / UNCHANGED / INCONCLUSIVE。 */
    private String verdict;

    private ExplainPlanSummary beforeSummary;

    private ExplainPlanSummary afterSummary;

    private List<ExplainPlanRisk> beforeRisks;

    private List<ExplainPlanRisk> afterRisks;

    /** 逐表/逐指标的差异说明，作为结论证据。 */
    private List<String> changes;

    private String comparedAt;

    public static ExplainPlanComparison fail(String message) {
        return ExplainPlanComparison.builder()
                .success(false)
                .message(message)
                .changes(List.of())
                .build();
    }
}
