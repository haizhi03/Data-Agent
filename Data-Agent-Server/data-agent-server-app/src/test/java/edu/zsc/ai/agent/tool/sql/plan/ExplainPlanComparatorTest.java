package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.ExplainPlanAnalyzer;
import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ExplainPlanComparatorTest {

    @Test
    void reportsInconclusiveForUnrecognizedOrTruncatedPlans() {
        var before = tabularPlan(10_000L);
        var unknown = ExplainPlanAnalyzer.analyze(ExplainPlanFormat.UNKNOWN,
                List.of("operator"), List.of(List.of("opaque operator")), "mysql", false, "after");

        assertEquals("INCONCLUSIVE", ExplainPlanComparator.compare(before, unknown).getVerdict());
        assertEquals("INCONCLUSIVE", ExplainPlanComparator.compare(before,
                tabularPlan(0L).toBuilder().truncated(true).build()).getVerdict());
    }

    @Test
    void distinguishesMissingEstimatesFromZeroRows() {
        var before = tabularPlan(10_000L);
        var noEstimate = tabularPlan(null);

        assertNull(noEstimate.getSummary().getMaxEstimatedRows());
        assertNull(noEstimate.getSummary().getTotalEstimatedRows());
        assertEquals("INCONCLUSIVE", ExplainPlanComparator.compare(before, noEstimate).getVerdict());
        assertEquals("IMPROVED", ExplainPlanComparator.compare(before, tabularPlan(0L)).getVerdict());
    }

    private static AgentExplainPlanResult tabularPlan(Long rows) {
        return ExplainPlanAnalyzer.analyze(ExplainPlanFormat.TABULAR,
                List.of("table", "type", "rows"), List.of(Arrays.asList("events", "ALL", rows)),
                "mysql", false, "query");
    }
}
