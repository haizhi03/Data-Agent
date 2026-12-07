package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DM 等返回的单列文本计划。只做保守的逐行识别；
 * 无法识别的计划保留为一条 TEXT 节点，风险判定会标记 LOW confidence。
 */
public final class TextPlanNormalizer implements PlanNormalizer {

    public static final TextPlanNormalizer INSTANCE = new TextPlanNormalizer();

    private static final Pattern ON_TABLE = Pattern.compile("\\bon\\s+([`\"\\w.]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAREN_TABLE = Pattern.compile("\\(([^()]{1,120})\\)");
    private static final Pattern USING_KEY = Pattern.compile("\\busing\\s+([`\"\\w]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROWS = Pattern.compile("\\brows\\s*[=:]\\s*([0-9,]+)", Pattern.CASE_INSENSITIVE);

    private TextPlanNormalizer() {
    }

    @Override
    public ExplainPlanFormat format() {
        return ExplainPlanFormat.TEXT;
    }

    @Override
    public List<ExplainPlanStep> normalize(List<String> columns, List<List<Object>> rows) {
        String text = PlanNormalizerSupport.joinAll(rows);
        if (StringUtils.isBlank(text)) {
            return List.of();
        }

        List<ExplainPlanStep> steps = new ArrayList<>();
        for (String rawLine : text.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            String upper = line.toUpperCase(Locale.ROOT);
            String accessType = accessType(upper);
            if (accessType == null) {
                continue;
            }
            steps.add(ExplainPlanStep.builder()
                    .order(steps.size())
                    .table(tableOf(line))
                    .accessType(accessType)
                    .key(keyOf(line))
                    .estimatedRows(rowsOf(line))
                    .extra(line)
                    .condition(accessType.equals("FILTER") ? line : null)
                    .build());
        }

        if (!steps.isEmpty()) {
            return List.copyOf(steps);
        }
        return List.of(ExplainPlanStep.builder()
                .order(0)
                .accessType("TEXT")
                .extra(PlanNormalizerSupport.truncate(text, 1000))
                .build());
    }

    private static String accessType(String upper) {
        if (upper.contains("FULL TABLE SCAN") || upper.contains("TABLE SCAN") || upper.contains("全表扫描")) {
            return "TABLE SCAN";
        }
        if (upper.contains("INDEX RANGE SCAN")) {
            return "INDEX RANGE SCAN";
        }
        if (upper.contains("INDEX SCAN")) {
            return "INDEX SCAN";
        }
        if (upper.contains("INDEX LOOKUP")) {
            return "INDEX LOOKUP";
        }
        if (upper.contains("TEMP TABLE") || upper.contains("TEMPORARY") || upper.contains("临时表")) {
            return "TEMPORARY";
        }
        if (upper.contains("FILESORT") || upper.contains("SORT")) {
            return "SORT";
        }
        if (upper.contains("HASH JOIN")) {
            return "HASH JOIN";
        }
        if (upper.contains("NESTED LOOP")) {
            return "NESTED LOOP";
        }
        return null;
    }

    private static String tableOf(String line) {
        Matcher on = ON_TABLE.matcher(line);
        if (on.find()) {
            return on.group(1);
        }
        Matcher paren = PAREN_TABLE.matcher(line);
        return paren.find() ? paren.group(1).trim() : null;
    }

    private static String keyOf(String line) {
        Matcher matcher = USING_KEY.matcher(line);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Long rowsOf(String line) {
        Matcher matcher = ROWS.matcher(line);
        return matcher.find() ? PlanNormalizerSupport.parseLong(matcher.group(1)) : null;
    }
}
