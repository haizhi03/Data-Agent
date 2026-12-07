package edu.zsc.ai.agent.tool.sql.plan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * MySQL EXPLAIN FORMAT=JSON：从 query_block/table 树提取节点。
 * JSON 提供 attached_condition、used_key_parts 和 cost，是索引建议的主要证据来源。
 */
public final class JsonPlanNormalizer implements PlanNormalizer {

    public static final JsonPlanNormalizer INSTANCE = new JsonPlanNormalizer();

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonPlanNormalizer() {
    }

    @Override
    public ExplainPlanFormat format() {
        return ExplainPlanFormat.JSON;
    }

    @Override
    public List<ExplainPlanStep> normalize(List<String> columns, List<List<Object>> rows) {
        String text = PlanNormalizerSupport.firstText(rows);
        if (StringUtils.isBlank(text)) {
            return List.of();
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JSON execution plan", e);
        }
        List<ExplainPlanStep> steps = new ArrayList<>();
        walk(root, steps, null, 0, new InheritedExtra());
        return List.copyOf(steps);
    }

    /**
     * An ordering/grouping operation applies once to the whole query block, not to every
     * table below it. The first table step carries the inherited extra; siblings do not,
     * otherwise a 2-table join reports filesort twice and skews the summary/comparison.
     */
    private static final class InheritedExtra {
        private String value;

        void merge(JsonNode operation) {
            value = mergeExtra(value, operation);
        }

        String take() {
            String current = value;
            value = null;
            return current;
        }
    }

    private void walk(JsonNode node, List<ExplainPlanStep> steps,
                      Integer parentOrder, int depth, InheritedExtra inheritedExtra) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                walk(child, steps, parentOrder, depth, inheritedExtra);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }

        if (node.has("table_name")) {
            int order = addTableStep(node, steps, parentOrder, depth, inheritedExtra.take());
            walk(node.get("materialized_from_subquery"), steps, order, depth + 1, new InheritedExtra());
            walk(node.get("attached_subqueries"), steps, order, depth + 1, new InheritedExtra());
            return;
        }
        if (node.has("table")) {
            walk(node.get("table"), steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("nested_loop")) {
            walk(node.get("nested_loop"), steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("ordering_operation")) {
            JsonNode operation = node.get("ordering_operation");
            inheritedExtra.merge(operation);
            walk(operation, steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("grouping_operation")) {
            JsonNode operation = node.get("grouping_operation");
            inheritedExtra.merge(operation);
            walk(operation, steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("duplicates_removal")) {
            JsonNode operation = node.get("duplicates_removal");
            inheritedExtra.merge(operation);
            walk(operation, steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("query_block")) {
            walk(node.get("query_block"), steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("union_result")) {
            walk(node.get("union_result").get("query_specifications"), steps, parentOrder, depth, inheritedExtra);
            return;
        }
        if (node.has("query_specifications")) {
            walk(node.get("query_specifications"), steps, parentOrder, depth + 1, inheritedExtra);
            return;
        }
        if (node.has("materialized_from_subquery")) {
            walk(node.get("materialized_from_subquery"), steps, parentOrder, depth + 1, inheritedExtra);
            return;
        }
        if (node.has("attached_subqueries")) {
            walk(node.get("attached_subqueries"), steps, parentOrder, depth + 1, inheritedExtra);
        }
    }

    private int addTableStep(JsonNode table, List<ExplainPlanStep> steps,
                             Integer parentOrder, int depth, String inheritedExtra) {
        int order = steps.size();
        String extra = mergeExtra(inheritedExtra, table);
        steps.add(ExplainPlanStep.builder()
                .order(order)
                .parentOrder(parentOrder)
                .depth(depth)
                .table(PlanNormalizerSupport.text(table, "table_name"))
                .accessType(PlanNormalizerSupport.text(table, "access_type"))
                .key(PlanNormalizerSupport.text(table, "key"))
                .usedKeyParts(PlanNormalizerSupport.join(table.get("used_key_parts")))
                .possibleKeys(PlanNormalizerSupport.join(table.get("possible_keys")))
                .estimatedRows(firstNonNull(
                        PlanNormalizerSupport.longValue(table, "rows_examined_per_scan"),
                        PlanNormalizerSupport.longValue(table, "rows_produced_per_join")))
                .filtered(PlanNormalizerSupport.doubleValue(table, "filtered"))
                .cost(PlanNormalizerSupport.text(table.path("cost_info"), "query_cost"))
                .condition(PlanNormalizerSupport.text(table, "attached_condition"))
                .extra(extra)
                .build());
        return order;
    }

    private static String mergeExtra(String inherited, JsonNode node) {
        Set<String> parts = new LinkedHashSet<>();
        if (StringUtils.isNotBlank(inherited)) {
            for (String part : inherited.split(";")) {
                if (StringUtils.isNotBlank(part)) {
                    parts.add(part.trim());
                }
            }
        }
        if (node == null) {
            return String.join("; ", parts);
        }
        if (node.path("using_filesort").asBoolean(false)) {
            parts.add("Using filesort");
        }
        if (node.path("using_temporary_table").asBoolean(false)) {
            parts.add("Using temporary");
        }
        if (node.path("using_index").asBoolean(false)) {
            parts.add("Using index");
        }
        JsonNode joinBufferNode = node.get("using_join_buffer");
        if (joinBufferNode != null && joinBufferNode.isTextual()) {
            String joinBuffer = joinBufferNode.asText();
            if (StringUtils.isNotBlank(joinBuffer)
                    && !"none".equalsIgnoreCase(joinBuffer)
                    && !"false".equalsIgnoreCase(joinBuffer)) {
                parts.add("Using join buffer (" + joinBuffer + ")");
            }
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    private static Long firstNonNull(Long first, Long second) {
        return first != null ? first : second;
    }
}
