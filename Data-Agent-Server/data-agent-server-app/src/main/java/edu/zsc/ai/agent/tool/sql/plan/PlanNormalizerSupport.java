package edu.zsc.ai.agent.tool.sql.plan;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 计划解析共用的取值/类型转换工具。 */
final class PlanNormalizerSupport {

    private PlanNormalizerSupport() {
    }

    static Map<String, Integer> indexMap(List<String> columns) {
        Map<String, Integer> indexes = new LinkedHashMap<>();
        if (columns == null) {
            return indexes;
        }
        for (int i = 0; i < columns.size(); i++) {
            String name = columns.get(i);
            if (StringUtils.isNotBlank(name)) {
                indexes.put(name.trim().toLowerCase(Locale.ROOT), i);
            }
        }
        return indexes;
    }

    static String cell(List<Object> row, Integer index) {
        if (row == null || index == null || index < 0 || index >= row.size()) {
            return null;
        }
        Object value = row.get(index);
        return value == null ? null : String.valueOf(value);
    }

    static String cell(List<Object> row, Map<String, Integer> indexes, String column) {
        return cell(row, indexes.get(column.toLowerCase(Locale.ROOT)));
    }

    static Long parseLong(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        String normalized = value.trim().replace(",", "");
        try {
            return Long.parseLong(normalized);
        } catch (NumberFormatException ignored) {
            try {
                return (long) Double.parseDouble(normalized);
            } catch (NumberFormatException ignoredAgain) {
                return null;
            }
        }
    }

    static Double parseDouble(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            return Double.parseDouble(value.trim().replace("%", ""));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static String joinAll(List<List<Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (List<Object> row : rows) {
            if (row == null) {
                continue;
            }
            for (Object value : row) {
                if (value != null) {
                    lines.add(String.valueOf(value));
                }
            }
        }
        return String.join("\n", lines);
    }

    static String firstText(List<List<Object>> rows) {
        if (rows == null) {
            return "";
        }
        for (List<Object> row : rows) {
            if (row == null) {
                continue;
            }
            for (Object value : row) {
                if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                    return String.valueOf(value);
                }
            }
        }
        return "";
    }

    static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asText();
    }

    static Long longValue(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asLong();
        }
        return parseLong(value.asText());
    }

    static Double doubleValue(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asDouble();
        }
        return parseDouble(value.asText());
    }

    static String join(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isArray()) {
            List<String> values = new ArrayList<>();
            node.forEach(item -> {
                if (item != null && !item.isNull()) {
                    values.add(item.asText());
                }
            });
            return values.isEmpty() ? null : String.join(", ", values);
        }
        return node.asText();
    }

    static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "...";
    }
}
