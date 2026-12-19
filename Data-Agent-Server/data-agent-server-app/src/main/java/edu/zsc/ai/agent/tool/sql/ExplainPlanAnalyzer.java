package edu.zsc.ai.agent.tool.sql;

import edu.zsc.ai.agent.tool.sql.model.AgentExplainPlanResult;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanRisk;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanSummary;
import edu.zsc.ai.agent.tool.sql.plan.PlanNormalizer;
import edu.zsc.ai.agent.tool.sql.plan.PlanNormalizerResolver;
import edu.zsc.ai.agent.tool.sql.plan.PlanSummaryCalculator;
import edu.zsc.ai.agent.tool.sql.plan.RiskDetector;
import edu.zsc.ai.agent.tool.sql.plan.TextPlanNormalizer;

import java.util.ArrayList;
import java.util.List;

/**
 * 执行计划后处理入口：截断 → 格式策略归一化 → 风险规则 → 摘要。
 * 具体格式解析和风险规则分别由 {@link PlanNormalizer}、{@link RiskDetector} 负责。
 */
public final class ExplainPlanAnalyzer {

    static final int MAX_PLAN_ROWS = 200;
    static final int MAX_PLAN_CHARS = 32 * 1024;

    private ExplainPlanAnalyzer() {
    }

    public record TruncatedPlan(List<List<Object>> rows, boolean truncated) {
    }

    /** 先按行数、再按字符数截断，任一触发都标记 truncated。 */
    public static TruncatedPlan truncate(List<List<Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return new TruncatedPlan(List.of(), false);
        }
        List<List<Object>> kept = new ArrayList<>();
        long chars = 0;
        for (List<Object> row : rows) {
            if (kept.size() >= MAX_PLAN_ROWS) {
                break;
            }
            long rowChars = row == null ? 0 : row.stream()
                    .mapToLong(value -> value == null ? 4 : String.valueOf(value).length())
                    .sum();
            if (chars + rowChars > MAX_PLAN_CHARS) {
                break;
            }
            kept.add(row == null ? List.of() : row);
            chars += rowChars;
        }
        return new TruncatedPlan(List.copyOf(kept), kept.size() < rows.size());
    }

    public static AgentExplainPlanResult analyze(ExplainPlanFormat detectedFormat,
                                                 List<String> columns, List<List<Object>> rows,
                                                 String dialect, boolean analyze,
                                                 boolean truncated, String sqlPreview) {
        Normalized normalized = normalize(detectedFormat, columns, rows);
        ExplainPlanFormat format = normalized.format();
        List<ExplainPlanStep> steps = normalized.steps();
        boolean stepsTruncated = steps.size() > MAX_PLAN_ROWS;
        if (stepsTruncated) {
            steps = List.copyOf(steps.subList(0, MAX_PLAN_ROWS));
        }
        List<ExplainPlanRisk> risks = RiskDetector.detect(steps, format);
        ExplainPlanSummary summary = PlanSummaryCalculator.summarize(steps, risks);
        return AgentExplainPlanResult.builder()
                .success(true)
                .dialect(dialect)
                .format(format)
                .steps(steps)
                .summary(summary)
                .columns(columns)
                .rows(rows)
                .risks(risks)
                .truncated(truncated || stepsTruncated)
                .cached(false)
                .analyze(analyze)
                .sqlPreview(sqlPreview)
                .build();
    }

    private static Normalized normalize(ExplainPlanFormat format,
                                        List<String> columns,
                                        List<List<Object>> rows) {
        // UNKNOWN 也走文本解析，并标记为 TEXT，让风险置信度保持 LOW，而不是被当成结构化计划。
        ExplainPlanFormat effectiveFormat = format == null || format == ExplainPlanFormat.UNKNOWN
                ? ExplainPlanFormat.TEXT : format;
        PlanNormalizer normalizer = PlanNormalizerResolver.resolve(effectiveFormat);
        try {
            List<ExplainPlanStep> steps = normalizer.normalize(columns, rows);
            if (!steps.isEmpty()) {
                return new Normalized(effectiveFormat, steps);
            }
        } catch (RuntimeException ignored) {
            // 计划格式识别错误或解析失败：退化为保守的文本识别，并按 TEXT 置信度标记风险。
        }
        return new Normalized(ExplainPlanFormat.TEXT, TextPlanNormalizer.INSTANCE.normalize(columns, rows));
    }

    private record Normalized(ExplainPlanFormat format, List<ExplainPlanStep> steps) {
    }
}
