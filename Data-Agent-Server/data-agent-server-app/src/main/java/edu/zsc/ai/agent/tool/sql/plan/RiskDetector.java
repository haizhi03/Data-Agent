package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanRisk;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 基于归一化节点判定风险。规则按“一条规则一个方法”组织，
 * 风险码和证据都在后端产生，模型只负责解释。
 */
public final class RiskDetector {

    static final int MAX_RISKS = 10;
    private static final long LARGE_ROW_ESTIMATE = 100_000L;
    private static final long VERY_LARGE_ROW_ESTIMATE = 1_000_000L;
    private static final double LOW_FILTERED = 10.0;

    private RiskDetector() {
    }

    public static List<ExplainPlanRisk> detect(List<ExplainPlanStep> steps, ExplainPlanFormat format) {
        if (steps == null || steps.isEmpty()) {
            return List.of();
        }
        Context context = new Context(format);
        for (ExplainPlanStep step : steps) {
            if (step == null) {
                continue;
            }
            fullTableScan(step, context);
            noIndex(step, context);
            filesort(step, context);
            temporaryTable(step, context);
            joinBuffer(step, context);
            rangeCheck(step, context);
            lowFiltered(step, context);
            largeRowEstimate(step, context);
        }
        return List.copyOf(context.risks);
    }

    private static void fullTableScan(ExplainPlanStep step, Context context) {
        if (!PlanStepPredicates.isFullScan(step.getAccessType())) {
            return;
        }
        long rows = rows(step);
        context.add(step, "FULL_TABLE_SCAN", rows >= 10_000 ? "HIGH" : "MEDIUM",
                prefix(step) + "全表扫描" + (rows > 0 ? "，预估 " + rows + " 行" : ""),
                "accessType=" + step.getAccessType(), structuredConfidence(context.format));
    }

    private static void noIndex(ExplainPlanStep step, Context context) {
        if (StringUtils.isNotBlank(step.getKey()) || isSingleRowAccess(step.getAccessType())
                || context.format == ExplainPlanFormat.TEXT || "TEXT".equalsIgnoreCase(step.getAccessType())) {
            return;
        }
        context.add(step, "NO_INDEX", "MEDIUM",
                prefix(step) + "未使用索引，访问方式为 "
                        + StringUtils.defaultIfBlank(step.getAccessType(), "UNKNOWN"),
                "key=null, accessType=" + StringUtils.defaultIfBlank(step.getAccessType(), "UNKNOWN"),
                structuredConfidence(context.format));
    }

    private static void filesort(ExplainPlanStep step, Context context) {
        if (!PlanStepPredicates.isFilesort(step)) {
            return;
        }
        context.add(step, "FILESORT", "MEDIUM",
                prefix(step) + "排序无法利用索引",
                "Extra=" + StringUtils.defaultIfBlank(step.getExtra(), "filesort"),
                structuredConfidence(context.format));
    }

    private static void temporaryTable(ExplainPlanStep step, Context context) {
        if (!PlanStepPredicates.isTemporaryTable(step)) {
            return;
        }
        context.add(step, "TEMPORARY_TABLE", "MEDIUM",
                prefix(step) + "使用临时表",
                "Extra=" + StringUtils.defaultIfBlank(step.getExtra(), "temporary"),
                structuredConfidence(context.format));
    }

    private static void joinBuffer(ExplainPlanStep step, Context context) {
        if (!PlanStepPredicates.containsAny(step.getExtra(), "Using join buffer", "JOIN BUFFER")) {
            return;
        }
        context.add(step, "JOIN_BUFFER", "MEDIUM",
                prefix(step) + "连接使用 join buffer，连接列可能缺少索引",
                "Extra=" + step.getExtra(),
                structuredConfidence(context.format));
    }

    private static void rangeCheck(ExplainPlanStep step, Context context) {
        if (!PlanStepPredicates.containsAny(step.getExtra(), "Range checked for each record")) {
            return;
        }
        context.add(step, "RANGE_CHECK", "MEDIUM",
                prefix(step) + "每个记录都需要重新选择索引范围，通常意味着缺少合适索引",
                "Extra=" + step.getExtra(),
                structuredConfidence(context.format));
    }

    private static void lowFiltered(ExplainPlanStep step, Context context) {
        Double filtered = step.getFiltered();
        long rows = rows(step);
        if (filtered == null || filtered <= 0 || filtered >= LOW_FILTERED || rows < 1_000) {
            return;
        }
        context.add(step, "LOW_FILTERED", "MEDIUM",
                prefix(step) + "过滤率仅 " + filtered + "%，扫描后大量行被丢弃",
                "filtered=" + filtered + ", rows=" + rows,
                thresholdConfidence(context.format));
    }

    private static void largeRowEstimate(ExplainPlanStep step, Context context) {
        long rows = rows(step);
        if (rows < LARGE_ROW_ESTIMATE) {
            return;
        }
        context.add(step, "LARGE_ROW_ESTIMATE", rows >= VERY_LARGE_ROW_ESTIMATE ? "HIGH" : "MEDIUM",
                prefix(step) + "预估扫描行数较大：" + rows,
                "rows=" + rows,
                thresholdConfidence(context.format));
    }

    private static boolean isSingleRowAccess(String accessType) {
        return StringUtils.equalsAnyIgnoreCase(accessType, "const", "system", "eq_ref");
    }

    private static long rows(ExplainPlanStep step) {
        return step.getEstimatedRows() == null ? 0L : step.getEstimatedRows();
    }

    private static String prefix(ExplainPlanStep step) {
        return StringUtils.isBlank(step.getTable()) ? "" : "表 " + step.getTable() + "：";
    }

    private static String structuredConfidence(ExplainPlanFormat format) {
        return format == ExplainPlanFormat.TEXT ? "LOW" : "HIGH";
    }

    private static String thresholdConfidence(ExplainPlanFormat format) {
        return format == ExplainPlanFormat.TEXT ? "LOW" : "MEDIUM";
    }

    private static final class Context {
        private final ExplainPlanFormat format;
        private final List<ExplainPlanRisk> risks = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();

        private Context(ExplainPlanFormat format) {
            this.format = format == null ? ExplainPlanFormat.UNKNOWN : format;
        }

        private void add(ExplainPlanStep step, String code, String severity,
                         String detail, String evidence, String confidence) {
            if (risks.size() >= MAX_RISKS) {
                return;
            }
            String key = code + "#" + step.getOrder();
            if (!seen.add(key)) {
                return;
            }
            risks.add(ExplainPlanRisk.builder()
                    .code(code)
                    .severity(severity)
                    .detail(detail)
                    .evidence(evidence)
                    .confidence(confidence)
                    .rowIndex(step.getOrder())
                    .build());
        }
    }
}
