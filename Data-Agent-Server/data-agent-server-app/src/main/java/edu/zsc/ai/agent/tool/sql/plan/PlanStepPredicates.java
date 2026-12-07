package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import org.apache.commons.lang3.StringUtils;

import java.util.Locale;

/**
 * 计划节点特征判断。风险判定和摘要统计必须使用同一套口径，
 * 否则会出现“摘要说 1 次全表扫描、风险列表却是 0 条”之类的不一致。
 */
final class PlanStepPredicates {

    private PlanStepPredicates() {
    }

    static boolean isFullScan(String accessType) {
        if (StringUtils.isBlank(accessType)) {
            return false;
        }
        String normalized = accessType.trim().toUpperCase(Locale.ROOT);
        return normalized.equals("ALL")
                || normalized.contains("TABLE SCAN")
                || normalized.equals("SEQ SCAN")
                || normalized.contains("全表扫描");
    }

    static boolean isFilesort(ExplainPlanStep step) {
        if (step == null) {
            return false;
        }
        return containsAny(step.getExtra(), "filesort")
                || "SORT".equalsIgnoreCase(step.getAccessType());
    }

    static boolean isTemporaryTable(ExplainPlanStep step) {
        if (step == null) {
            return false;
        }
        return containsAny(step.getExtra(), "temporary", "TEMP TABLE")
                || "TEMPORARY".equalsIgnoreCase(step.getAccessType());
    }

    static boolean containsAny(String value, String... needles) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        for (String needle : needles) {
            if (StringUtils.containsIgnoreCase(value, needle)) {
                return true;
            }
        }
        return false;
    }
}
