package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** MySQL 默认 EXPLAIN 表格：id/select_type/table/type/key/rows/filtered/Extra。 */
public final class TabularPlanNormalizer implements PlanNormalizer {

    public static final TabularPlanNormalizer INSTANCE = new TabularPlanNormalizer();

    private TabularPlanNormalizer() {
    }

    @Override
    public ExplainPlanFormat format() {
        return ExplainPlanFormat.TABULAR;
    }

    @Override
    public List<ExplainPlanStep> normalize(List<String> columns, List<List<Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> indexes = PlanNormalizerSupport.indexMap(columns);
        List<ExplainPlanStep> steps = new ArrayList<>(rows.size());
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            List<Object> row = rows.get(rowIndex);
            if (row == null) {
                continue;
            }
            steps.add(ExplainPlanStep.builder()
                    .order(steps.size())
                    .table(PlanNormalizerSupport.cell(row, indexes, "table"))
                    .accessType(PlanNormalizerSupport.cell(row, indexes, "type"))
                    .key(PlanNormalizerSupport.cell(row, indexes, "key"))
                    .possibleKeys(PlanNormalizerSupport.cell(row, indexes, "possible_keys"))
                    .keyLength(PlanNormalizerSupport.cell(row, indexes, "key_len"))
                    .estimatedRows(PlanNormalizerSupport.parseLong(
                            PlanNormalizerSupport.cell(row, indexes, "rows")))
                    .filtered(PlanNormalizerSupport.parseDouble(
                            PlanNormalizerSupport.cell(row, indexes, "filtered")))
                    .extra(PlanNormalizerSupport.cell(row, indexes, "extra"))
                    .condition(PlanNormalizerSupport.cell(row, indexes, "ref"))
                    .build());
        }
        return List.copyOf(steps);
    }
}
