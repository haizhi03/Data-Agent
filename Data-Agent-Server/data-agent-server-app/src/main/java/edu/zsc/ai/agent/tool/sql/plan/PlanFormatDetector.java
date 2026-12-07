package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 从返回列/首行内容判断执行计划格式。 */
public final class PlanFormatDetector {

    private PlanFormatDetector() {
    }

    public static ExplainPlanFormat detect(List<String> columns, List<List<Object>> rows) {
        if (columns == null || columns.isEmpty()) {
            return ExplainPlanFormat.TEXT;
        }

        Map<String, Integer> indexes = PlanNormalizerSupport.indexMap(columns);
        if (indexes.containsKey("type")
                && (indexes.containsKey("table") || indexes.containsKey("select_type") || indexes.containsKey("id"))) {
            return ExplainPlanFormat.TABULAR;
        }

        if (columns.size() == 1) {
            String text = PlanNormalizerSupport.firstText(rows);
            String trimmed = text == null ? "" : text.trim();
            if (trimmed.startsWith("{")) {
                return ExplainPlanFormat.JSON;
            }
            String upper = trimmed.toUpperCase(Locale.ROOT);
            if (trimmed.contains("->") && (upper.contains("TABLE SCAN")
                    || upper.contains("INDEX LOOKUP")
                    || upper.contains("NESTED LOOP")
                    || upper.contains("HASH JOIN"))) {
                return ExplainPlanFormat.TREE;
            }
            return ExplainPlanFormat.TEXT;
        }

        String firstColumn = columns.get(0);
        if (StringUtils.containsIgnoreCase(firstColumn, "explain")
                || StringUtils.containsIgnoreCase(firstColumn, "plan")) {
            return ExplainPlanFormat.TEXT;
        }
        return ExplainPlanFormat.UNKNOWN;
    }
}
