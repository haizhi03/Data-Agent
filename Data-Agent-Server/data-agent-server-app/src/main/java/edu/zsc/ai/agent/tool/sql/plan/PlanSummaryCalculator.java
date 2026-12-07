package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanRisk;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanSummary;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 从归一化节点和风险计算 UI/模型共用的摘要。 */
public final class PlanSummaryCalculator {

    private PlanSummaryCalculator() {
    }

    public static ExplainPlanSummary summarize(List<ExplainPlanStep> steps, List<ExplainPlanRisk> risks) {
        List<ExplainPlanStep> safeSteps = steps == null ? List.of() : steps;
        List<ExplainPlanRisk> safeRisks = risks == null ? List.of() : risks;

        int fullScans = (int) safeSteps.stream()
                .filter(step -> PlanStepPredicates.isFullScan(step.getAccessType()))
                .count();
        int filesorts = (int) safeSteps.stream().filter(PlanStepPredicates::isFilesort).count();
        int temporaryTables = (int) safeSteps.stream().filter(PlanStepPredicates::isTemporaryTable).count();
        long maxRows = safeSteps.stream()
                .mapToLong(step -> step.getEstimatedRows() == null ? 0L : step.getEstimatedRows())
                .max()
                .orElse(0L);
        long totalRows = safeSteps.stream()
                .mapToLong(step -> step.getEstimatedRows() == null ? 0L : step.getEstimatedRows())
                .reduce(0L, (left, right) -> left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right);

        Set<String> indexes = new LinkedHashSet<>();
        for (ExplainPlanStep step : safeSteps) {
            if (StringUtils.isNotBlank(step.getKey())) {
                indexes.add(step.getKey().trim());
            }
        }

        return ExplainPlanSummary.builder()
                .stepCount(safeSteps.size())
                .fullScanCount(fullScans)
                .noIndexCount(count(safeRisks, "NO_INDEX"))
                .filesortCount(Math.max(filesorts, count(safeRisks, "FILESORT")))
                .temporaryTableCount(Math.max(temporaryTables, count(safeRisks, "TEMPORARY_TABLE")))
                .maxEstimatedRows(maxRows)
                .totalEstimatedRows(totalRows)
                .usedIndexes(List.copyOf(indexes))
                .riskCount(safeRisks.size())
                .build();
    }

    private static int count(List<ExplainPlanRisk> risks, String code) {
        return (int) risks.stream().filter(risk -> code.equals(risk.getCode())).count();
    }

}
