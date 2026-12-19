package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MySQL EXPLAIN FORMAT=TREE / EXPLAIN ANALYZE 的树形文本。
 * 以缩进建立父子关系，保留 cost/rows 作为证据。
 */
public final class TreePlanNormalizer implements PlanNormalizer {

    public static final TreePlanNormalizer INSTANCE = new TreePlanNormalizer();

    private static final Pattern ON_TABLE = Pattern.compile("\\bon\\s+([`\"\\w.]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern USING_KEY = Pattern.compile("\\busing\\s+([`\"\\w]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern COST = Pattern.compile("cost=([0-9.eE+-]+)");
    private static final Pattern ROWS = Pattern.compile("rows=([0-9.eE+-]+)");

    private TreePlanNormalizer() {
    }

    @Override
    public ExplainPlanFormat format() {
        return ExplainPlanFormat.TREE;
    }

    @Override
    public List<ExplainPlanStep> normalize(List<String> columns, List<List<Object>> rows) {
        String text = PlanNormalizerSupport.joinAll(rows);
        if (StringUtils.isBlank(text)) {
            return List.of();
        }

        List<ExplainPlanStep> steps = new ArrayList<>();
        Deque<int[]> parents = new ArrayDeque<>();
        for (String rawLine : text.split("\\R")) {
            String leadingTrimmed = rawLine.stripLeading();
            if (!leadingTrimmed.startsWith("->")) {
                continue;
            }
            int depth = Math.min(20, (rawLine.length() - leadingTrimmed.length()) / 4);
            String content = leadingTrimmed.substring(2).trim();
            if (content.isEmpty()) {
                continue;
            }
            while (!parents.isEmpty() && parents.peek()[0] >= depth) {
                parents.pop();
            }
            Integer parentOrder = parents.isEmpty() ? null : parents.peek()[1];
            String accessType = accessType(content);
            ExplainPlanStep step = ExplainPlanStep.builder()
                    .order(steps.size())
                    .parentOrder(parentOrder)
                    .depth(depth)
                    .table(tableOf(content))
                    .accessType(accessType)
                    .key(keyOf(content))
                    .estimatedRows(rowsOf(content))
                    .cost(costOf(content))
                    .extra(content)
                    .condition(conditionOf(content, accessType))
                    .build();
            parents.push(new int[]{depth, step.getOrder()});
            steps.add(step);
        }
        return List.copyOf(steps);
    }

    private static String accessType(String content) {
        String upper = content.toUpperCase(Locale.ROOT);
        if (upper.startsWith("COVERING INDEX")) {
            return "index";
        }
        if (upper.startsWith("SINGLE-ROW INDEX LOOKUP")) {
            return "const";
        }
        if (upper.startsWith("INDEX RANGE SCAN")) {
            return "range";
        }
        if (upper.startsWith("INDEX LOOKUP")) {
            return "ref";
        }
        if (upper.startsWith("TABLE SCAN")) {
            return "ALL";
        }
        if (upper.startsWith("FILTER")) {
            return "FILTER";
        }
        if (upper.startsWith("SORT") || upper.contains("FILESORT")) {
            return "SORT";
        }
        if (upper.startsWith("AGGREGATE")) {
            return "AGGREGATE";
        }
        if (upper.startsWith("NESTED LOOP")) {
            return "NESTED_LOOP";
        }
        if (upper.startsWith("HASH JOIN")) {
            return "HASH_JOIN";
        }
        if (upper.contains("TEMPORARY TABLE")) {
            return "TEMPORARY";
        }
        return "NODE";
    }

    private static String tableOf(String content) {
        Matcher matcher = ON_TABLE.matcher(content);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String keyOf(String content) {
        Matcher matcher = USING_KEY.matcher(content);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Long rowsOf(String content) {
        Matcher matcher = ROWS.matcher(content);
        return matcher.find() ? PlanNormalizerSupport.parseLong(matcher.group(1)) : null;
    }

    private static String costOf(String content) {
        Matcher matcher = COST.matcher(content);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String conditionOf(String content, String accessType) {
        if ("FILTER".equals(accessType)) {
            String value = content.substring("Filter:".length()).trim();
            return value.isEmpty() ? content : value;
        }
        return null;
    }
}
