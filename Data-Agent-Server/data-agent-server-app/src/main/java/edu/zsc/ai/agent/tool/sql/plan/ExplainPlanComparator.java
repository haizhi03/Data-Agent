package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanComparison;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanRisk;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanSummary;
import org.apache.commons.lang3.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 改写前后计划对比的纯逻辑，便于单测。 */
public final class ExplainPlanComparator {

    private ExplainPlanComparator() {
    }

    public static ExplainPlanComparison compare(AgentExplainPlanResult before,
                                                AgentExplainPlanResult after) {
        if (before == null || after == null || before.getSummary() == null || after.getSummary() == null) {
            return ExplainPlanComparison.fail("缺少可比较的执行计划摘要。");
        }

        ExplainPlanSummary beforeSummary = before.getSummary();
        ExplainPlanSummary afterSummary = after.getSummary();
        List<ExplainPlanRisk> beforeRisks = safe(before.getRisks());
        List<ExplainPlanRisk> afterRisks = safe(after.getRisks());
        List<String> changes = new ArrayList<>();
        List<ExplainPlanStep> beforeSteps = safeSteps(before.getSteps());
        List<ExplainPlanStep> afterSteps = safeSteps(after.getSteps());
        Long beforeRows = beforeSummary.getMaxEstimatedRows();
        Long afterRows = afterSummary.getMaxEstimatedRows();
        boolean comparable = !before.isTruncated() && !after.isTruncated()
                && hasRecognizedSteps(beforeSteps) && hasRecognizedSteps(afterSteps)
                && (beforeRows == null) == (afterRows == null);
        String verdict = "INCONCLUSIVE";
        String message = "执行计划缺少可比较的数据，无法判断改写效果。";
        if (comparable) {
            compareSteps(beforeSteps, afterSteps, changes);
            if (beforeRows != null && afterRows != null) {
                compareMetric("最大预估行数", beforeRows, afterRows, changes);
            }
            compareMetric("全表扫描节点", beforeSummary.getFullScanCount(), afterSummary.getFullScanCount(), changes);
            compareMetric("filesort 节点", beforeSummary.getFilesortCount(), afterSummary.getFilesortCount(), changes);
            compareMetric("临时表节点", beforeSummary.getTemporaryTableCount(), afterSummary.getTemporaryTableCount(), changes);
            compareRisks(beforeRisks, afterRisks, changes);

            boolean improved = isImproved(beforeSummary, afterSummary, beforeRisks, afterRisks);
            boolean regressed = isRegressed(beforeSummary, afterSummary, beforeRisks, afterRisks);
            verdict = improved && regressed
                    ? "INCONCLUSIVE"
                    : improved ? "IMPROVED" : regressed ? "REGRESSED" : "UNCHANGED";
            message = message(verdict);
        } else {
            changes.add(message);
        }

        return ExplainPlanComparison.builder()
                .success(true)
                .message(message)
                .dialect(before.getDialect())
                .verdict(verdict)
                .beforeSummary(beforeSummary)
                .afterSummary(afterSummary)
                .beforeRisks(beforeRisks)
                .afterRisks(afterRisks)
                .changes(List.copyOf(changes))
                .comparedAt(Instant.now().toString())
                .build();
    }

    private static boolean hasRecognizedSteps(List<ExplainPlanStep> steps) {
        return steps.stream().anyMatch(step -> step != null && StringUtils.isNotBlank(step.getAccessType())
                && !"TEXT".equalsIgnoreCase(step.getAccessType()));
    }

    private static void compareSteps(List<ExplainPlanStep> before, List<ExplainPlanStep> after,
                                     List<String> changes) {
        Map<String, ExplainPlanStep> beforeByTable = byTable(before);
        Map<String, ExplainPlanStep> afterByTable = byTable(after);
        Set<String> tables = new LinkedHashSet<>(beforeByTable.keySet());
        tables.addAll(afterByTable.keySet());
        for (String table : tables) {
            ExplainPlanStep beforeStep = beforeByTable.get(table);
            ExplainPlanStep afterStep = afterByTable.get(table);
            if (beforeStep == null || afterStep == null) {
                continue;
            }
            if (!Objects.equals(normalize(beforeStep.getAccessType()), normalize(afterStep.getAccessType()))) {
                changes.add(table + "：访问方式 " + defaultUnknown(beforeStep.getAccessType())
                        + " -> " + defaultUnknown(afterStep.getAccessType()));
            }
            if (!StringUtils.equalsIgnoreCase(beforeStep.getKey(), afterStep.getKey())) {
                changes.add(table + "：使用索引 " + defaultNone(beforeStep.getKey())
                        + " -> " + defaultNone(afterStep.getKey()));
            }
            Long beforeRows = beforeStep.getEstimatedRows();
            Long afterRows = afterStep.getEstimatedRows();
            if (beforeRows != null && afterRows != null && !beforeRows.equals(afterRows)) {
                changes.add(table + "：预估行数 " + beforeRows + " -> " + afterRows);
            }
        }
    }

    private static Map<String, ExplainPlanStep> byTable(List<ExplainPlanStep> steps) {
        Map<String, ExplainPlanStep> result = new LinkedHashMap<>();
        for (ExplainPlanStep step : steps) {
            if (step != null && StringUtils.isNotBlank(step.getTable())) {
                result.putIfAbsent(step.getTable().toLowerCase(Locale.ROOT), step);
            }
        }
        return result;
    }

    private static void compareMetric(String label, long before, long after, List<String> changes) {
        if (before != after) {
            changes.add(label + "：" + before + " -> " + after);
        }
    }

    private static void compareRisks(List<ExplainPlanRisk> before, List<ExplainPlanRisk> after,
                                     List<String> changes) {
        Set<String> beforeCodes = codes(before);
        Set<String> afterCodes = codes(after);
        for (String code : afterCodes) {
            if (!beforeCodes.contains(code)) {
                changes.add("新增风险 " + code);
            }
        }
        for (String code : beforeCodes) {
            if (!afterCodes.contains(code)) {
                changes.add("消除风险 " + code);
            }
        }
    }

    private static Set<String> codes(List<ExplainPlanRisk> risks) {
        Set<String> codes = new LinkedHashSet<>();
        for (ExplainPlanRisk risk : risks) {
            if (risk != null && StringUtils.isNotBlank(risk.getCode())) {
                codes.add(risk.getCode());
            }
        }
        return codes;
    }

    private static boolean isImproved(ExplainPlanSummary before, ExplainPlanSummary after,
                                      List<ExplainPlanRisk> beforeRisks, List<ExplainPlanRisk> afterRisks) {
        return ratioImproved(before.getMaxEstimatedRows(), after.getMaxEstimatedRows())
                || after.getFullScanCount() < before.getFullScanCount()
                || after.getFilesortCount() < before.getFilesortCount()
                || after.getTemporaryTableCount() < before.getTemporaryTableCount()
                || afterRisks.size() < beforeRisks.size();
    }

    private static boolean isRegressed(ExplainPlanSummary before, ExplainPlanSummary after,
                                       List<ExplainPlanRisk> beforeRisks, List<ExplainPlanRisk> afterRisks) {
        return ratioRegressed(before.getMaxEstimatedRows(), after.getMaxEstimatedRows())
                || after.getFullScanCount() > before.getFullScanCount()
                || after.getFilesortCount() > before.getFilesortCount()
                || after.getTemporaryTableCount() > before.getTemporaryTableCount()
                || afterRisks.size() > beforeRisks.size();
    }

    private static boolean ratioImproved(Long before, Long after) {
        return before != null && after != null && after < before * 0.8;
    }

    private static boolean ratioRegressed(Long before, Long after) {
        return before != null && after != null && after > before * 1.2;
    }

    private static String message(String verdict) {
        return switch (verdict) {
            case "IMPROVED" -> "改写后计划整体改善，请结合 changes 引用具体指标。";
            case "REGRESSED" -> "改写后计划整体退化，不建议直接采用。";
            case "UNCHANGED" -> "改写前后计划没有明显差异。";
            default -> "改写后部分指标改善、部分退化，需要结合实际数据量判断。";
        };
    }

    private static List<ExplainPlanRisk> safe(List<ExplainPlanRisk> risks) {
        return risks == null ? List.of() : risks;
    }

    private static List<ExplainPlanStep> safeSteps(List<ExplainPlanStep> steps) {
        return steps == null ? List.of() : steps;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String defaultUnknown(String value) {
        return StringUtils.defaultIfBlank(value, "UNKNOWN");
    }

    private static String defaultNone(String value) {
        return StringUtils.defaultIfBlank(value, "none");
    }
}
