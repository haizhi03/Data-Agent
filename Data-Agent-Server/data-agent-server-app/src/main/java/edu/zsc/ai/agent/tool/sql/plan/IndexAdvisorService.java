package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.SqlIdentifierSupport;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;
import edu.zsc.ai.agent.tool.sql.model.IndexAdvisorResult;
import edu.zsc.ai.agent.tool.sql.model.IndexSuggestion;
import edu.zsc.ai.plugin.capability.SqlIdentifierEscaper;
import edu.zsc.ai.plugin.model.metadata.IndexMetadata;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 索引建议的纯逻辑：输入计划节点 + 表元数据，输出候选索引。
 * 不访问数据库、不执行 DDL，便于单测；I/O 由 IndexAdvisorTool 负责。
 */
@Service
public class IndexAdvisorService {

    private static final int MAX_COLUMNS = 4;
    private static final int MAX_INDEX_NAME = 60;
    /** 低于该行数时，索引对当前数据量几乎没有收益，置信度直接降为 LOW。 */
    private static final long SMALL_TABLE_ROWS = 1_000L;
    /** 万级以下数据量，索引收益有限，置信度最多给到 MEDIUM。 */
    private static final long MODERATE_TABLE_ROWS = 10_000L;
    private static final Pattern COLUMN_OPERATOR = Pattern.compile(
            "(?i)([`\"\\w$.]+)\\s*(?:NOT\\s+)?"
                    + "(=|<>|!=|<=|>=|<|>|\\bLIKE\\b|\\bIN\\b|\\bBETWEEN\\b|\\bIS\\s+(?:NOT\\s+)?NULL\\b)");
    private static final Pattern JOIN_EQUALITY = Pattern.compile(
            "(?i)([`\"\\w$.]+)\\s*=\\s*([`\"\\w$.]+)");
    private static final Pattern DDL_COLUMN = Pattern.compile(
            "(?m)^\\s*[`\"]?([A-Za-z_][\\w$]*)[`\"]?\\s+(?:[A-Za-z]|\\()");
    private static final Set<String> DDL_KEYWORDS = Set.of(
            "CREATE", "ALTER", "TABLE", "PRIMARY", "KEY", "INDEX", "UNIQUE", "CONSTRAINT",
            "FOREIGN", "CHECK", "FULLTEXT", "SPATIAL", "ENGINE", "DEFAULT", "COMMENT",
            "PARTITION", "WITH");

    public record TableMeta(String table,
                            String qualifiedTable,
                            Long rowCount,
                            List<IndexMetadata> indexes,
                            String ddl) {
    }

    public record SuggestRequest(String dialect,
                                 ExplainPlanFormat format,
                                 List<ExplainPlanStep> steps,
                                 List<String> fallbackColumns,
                                 Map<String, String> aliasToTable,
                                 List<TableMeta> tables,
                                 SqlIdentifierEscaper escaper) {
    }

    public IndexAdvisorResult suggest(SuggestRequest request) {
        List<IndexSuggestion> suggestions = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (TableMeta table : request.tables()) {
            if (table == null || StringUtils.isBlank(table.table())) {
                continue;
            }
            List<String> existing = existingIndexes(table);
            Candidates candidates = candidateColumns(table, request);
            List<String> columns = candidates.columns();
            Set<String> excluded = new LinkedHashSet<>(candidates.wildcardBlocked());
            excluded.removeAll(columns);
            if (!excluded.isEmpty()) {
                warnings.add("表 " + table.table() + "：" + excluded
                        + " 仅出现在前导通配 LIKE 条件下，B-tree 索引无法使用，已排除。");
            }
            if (columns.isEmpty()) {
                if (excluded.isEmpty()) {
                    warnings.add("表 " + table.table() + "：未从计划/条件中识别到可用索引列，需人工确认过滤与连接列。");
                }
                continue;
            }
            if (coveredByExisting(columns, table.indexes())) {
                warnings.add("表 " + table.table() + "：候选列 " + columns
                        + " 已被现有索引覆盖，无需重复创建。");
                continue;
            }
            if (candidates.usedFallback()) {
                warnings.add("表 " + table.table()
                        + "：执行计划未提供可用谓词列，候选列来自 SQL 中出现的列，需人工确认。");
            }
            if (isSmallTable(table)) {
                warnings.add("表 " + table.table() + " 仅约 " + table.rowCount()
                        + " 行，索引对当前数据量几乎没有收益；建议数据量显著增长后再评估。");
            }
            suggestions.add(IndexSuggestion.builder()
                    .table(table.table())
                    .columns(columns)
                    .ddl(buildDdl(table, columns, request.escaper()))
                    .reason(reason(table, columns))
                    .expectedBenefit(benefit(table, columns))
                    .confidence(confidence(request.format(), table, candidates.usedFallback()))
                    .existingIndexes(existing)
                    .caution("新增索引会增加写入成本与存储；请先在测试环境验证，确认不会与现有索引重复。")
                    .build());
        }

        if (suggestions.isEmpty() && warnings.isEmpty()) {
            warnings.add("未识别到可建议的索引；如果查询本身已经使用索引，通常无需新增。");
        }

        String message = suggestions.isEmpty()
                ? "未生成新的索引建议。"
                : "生成 " + suggestions.size() + " 条候选索引；DDL 仅作为建议，未执行。";
        return IndexAdvisorResult.builder()
                .success(true)
                .message(message)
                .dialect(request.dialect())
                .tables(request.tables().stream().map(TableMeta::table).toList())
                .suggestions(List.copyOf(suggestions))
                .warnings(List.copyOf(warnings))
                .analyzedAt(Instant.now().toString())
                .build();
    }

    private record Candidates(List<String> columns, Set<String> wildcardBlocked, boolean usedFallback) {
    }

    private static Candidates candidateColumns(TableMeta table, SuggestRequest request) {
        Set<String> ddlColumns = ddlColumns(table.ddl());
        Map<String, Integer> ranked = new LinkedHashMap<>();
        Set<String> wildcardBlocked = new LinkedHashSet<>();
        Set<String> usable = new LinkedHashSet<>();
        boolean usedFallback = false;
        if (request.steps() != null) {
            for (ExplainPlanStep step : request.steps()) {
                if (!matches(table.table(), step.getTable(), request.aliasToTable())) {
                    continue;
                }
                collectConditionColumns(step.getCondition(), ddlColumns, ranked, wildcardBlocked, usable);
            }
        }
        // 同一列若还出现在可用的等值/范围条件下，则不应因为它同时有前导通配 LIKE 而被剔除。
        ranked.keySet().removeIf(column -> wildcardBlocked.contains(column) && !usable.contains(column));
        if (ranked.isEmpty() && request.fallbackColumns() != null) {
            for (String column : request.fallbackColumns()) {
                String normalized = SqlIdentifierSupport.stripQualifier(column);
                if (wildcardBlocked.contains(normalized) && !usable.contains(normalized)) {
                    // 该列只出现在前导通配 LIKE 里，回退逻辑不能再把它加回来。
                    continue;
                }
                if (ddlColumns.isEmpty() || containsIgnoreCase(ddlColumns, normalized)) {
                    if (!ranked.containsKey(normalized)) {
                        ranked.put(normalized, 3);
                        usedFallback = true;
                    }
                }
            }
        }
        List<String> columns = ranked.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.naturalOrder()))
                .map(Map.Entry::getKey)
                .distinct()
                .limit(MAX_COLUMNS)
                .toList();
        return new Candidates(columns, wildcardBlocked, usedFallback);
    }

    private static void collectConditionColumns(String condition, Set<String> ddlColumns,
                                                Map<String, Integer> ranked,
                                                Set<String> wildcardBlocked,
                                                Set<String> usable) {
        if (StringUtils.isBlank(condition)) {
            return;
        }
        Matcher matcher = COLUMN_OPERATOR.matcher(condition);
        while (matcher.find()) {
            String column = SqlIdentifierSupport.stripQualifier(matcher.group(1));
            String operator = matcher.group(2).toUpperCase(Locale.ROOT);
            if (!isUsableColumn(column, ddlColumns)) {
                continue;
            }
            if ("LIKE".equals(operator) && startsWithWildcard(condition, matcher.end())) {
                wildcardBlocked.add(column);
                continue;
            }
            usable.add(column);
            ranked.merge(column, rank(operator), Math::min);
        }
        Matcher join = JOIN_EQUALITY.matcher(condition);
        while (join.find()) {
            for (int i = 1; i <= 2; i++) {
                String column = SqlIdentifierSupport.stripQualifier(join.group(i));
                if (isUsableColumn(column, ddlColumns)) {
                    usable.add(column);
                    ranked.merge(column, 1, Math::min);
                }
            }
        }
    }

    /**
     * 判断 LIKE 右侧的字面量是否以前导通配符开头：{@code '%x'} / {@code '_x'} 无法走 B-tree 索引。
     */
    private static boolean startsWithWildcard(String condition, int fromIndex) {
        if (fromIndex >= condition.length()) {
            return false;
        }
        String rest = condition.substring(fromIndex).stripLeading();
        if (rest.isEmpty()) {
            return false;
        }
        char first = rest.charAt(0);
        String literal;
        if (first == '\'' || first == '"' || first == '`') {
            int end = rest.indexOf(first, 1);
            literal = end > 0 ? rest.substring(1, end) : rest.substring(1);
        } else {
            int end = 0;
            while (end < rest.length() && !Character.isWhitespace(rest.charAt(end))
                    && rest.charAt(end) != ')' && rest.charAt(end) != '(') {
                end++;
            }
            literal = rest.substring(0, end);
        }
        return literal.startsWith("%") || literal.startsWith("_");
    }

    private static int rank(String operator) {
        String normalized = operator.replaceAll("\\s+", " ").trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "=", "IN", "IS NULL", "IS NOT NULL" -> 0;
            default -> 2;
        };
    }

    private static boolean isUsableColumn(String column, Set<String> ddlColumns) {
        if (StringUtils.isBlank(column) || column.length() > 128) {
            return false;
        }
        if (Character.isDigit(column.charAt(0))) {
            return false;
        }
        return ddlColumns.isEmpty() || containsIgnoreCase(ddlColumns, column);
    }

    private static boolean matches(String table, String stepTable, Map<String, String> aliases) {
        if (StringUtils.isBlank(stepTable)) {
            return false;
        }
        String actual = stepTable;
        if (aliases != null) {
            for (Map.Entry<String, String> entry : aliases.entrySet()) {
                if (StringUtils.equalsIgnoreCase(entry.getKey(), stepTable)) {
                    actual = entry.getValue();
                    break;
                }
            }
        }
        return StringUtils.equalsIgnoreCase(SqlIdentifierSupport.stripQualifier(actual), SqlIdentifierSupport.stripQualifier(table));
    }

    private static boolean coveredByExisting(List<String> candidate, List<IndexMetadata> indexes) {
        if (indexes == null) {
            return false;
        }
        for (IndexMetadata index : indexes) {
            // FULLTEXT/SPATIAL 索引不能替代 B-tree 等值/范围索引，不能算作“已覆盖”。
            if (isSpecializedIndex(index.type())) {
                continue;
            }
            List<String> existing = index.columns();
            if (existing == null || existing.size() < candidate.size()) {
                continue;
            }
            boolean prefix = true;
            for (int i = 0; i < candidate.size(); i++) {
                if (!StringUtils.equalsIgnoreCase(candidate.get(i), existing.get(i))) {
                    prefix = false;
                    break;
                }
            }
            if (prefix) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSpecializedIndex(String type) {
        if (StringUtils.isBlank(type)) {
            return false;
        }
        String normalized = type.toUpperCase(Locale.ROOT);
        return normalized.contains("FULLTEXT") || normalized.contains("SPATIAL");
    }

    private static List<String> existingIndexes(TableMeta table) {
        if (table.indexes() == null) {
            return List.of();
        }
        return table.indexes().stream()
                .map(index -> index.name() + "("
                        + (index.columns() == null ? "" : String.join(", ", index.columns())) + ")")
                .toList();
    }

    private static String buildDdl(TableMeta table, List<String> columns, SqlIdentifierEscaper escaper) {
        String tableName = quoteQualified(table.qualifiedTable(), escaper);
        String columnList = columns.stream()
                .map(escaper::quoteIdentifier)
                .reduce((left, right) -> left + ", " + right)
                .orElse("");
        return "CREATE INDEX " + quoteIndexName(table.table(), columns, escaper)
                + " ON " + tableName + " (" + columnList + ")";
    }

    private static String quoteQualified(String qualified, SqlIdentifierEscaper escaper) {
        if (StringUtils.isBlank(qualified)) {
            return "";
        }
        return Arrays.stream(qualified.split("\\."))
                .map(StringUtils::trimToEmpty)
                .filter(StringUtils::isNotBlank)
                .map(escaper::quoteIdentifier)
                .reduce((left, right) -> left + "." + right)
                .orElse("");
    }

    private static String quoteIndexName(String table, List<String> columns, SqlIdentifierEscaper escaper) {
        String raw = "idx_" + sanitize(table) + "_" + String.join("_", columns);
        if (raw.length() > MAX_INDEX_NAME) {
            raw = raw.substring(0, MAX_INDEX_NAME);
        }
        return escaper.quoteIdentifier(raw);
    }

    private static String sanitize(String value) {
        return StringUtils.defaultString(value).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_]", "_");
    }

    private static String reason(TableMeta table, List<String> columns) {
        return "查询条件/连接条件涉及 " + String.join(", ", columns)
                + (table.rowCount() == null ? "" : "；表约 " + table.rowCount() + " 行")
                + "，现有索引未覆盖该列顺序。";
    }

    private static String benefit(TableMeta table, List<String> columns) {
        String prefix = "索引 " + String.join(" + ", columns) + " 可用于等值/范围/连接过滤";
        if (isSmallTable(table)) {
            return prefix + "；但表仅约 " + table.rowCount()
                    + " 行，索引对当前数据量几乎没有收益，只在数据量显著增长后才有意义。";
        }
        if (table.rowCount() != null && table.rowCount() > 0) {
            return prefix + "，预计减少全表扫描；具体收益需在测试环境用 EXPLAIN 验证（表约 "
                    + table.rowCount() + " 行）。";
        }
        return prefix + "；具体收益需在测试环境用 EXPLAIN 验证。";
    }

    private static boolean isSmallTable(TableMeta table) {
        return table.rowCount() != null && table.rowCount() < SMALL_TABLE_ROWS;
    }

    private static String confidence(ExplainPlanFormat format, TableMeta table, boolean usedFallback) {
        int level;
        if (format == ExplainPlanFormat.JSON || format == ExplainPlanFormat.TREE) {
            level = 3;
        } else if (format == ExplainPlanFormat.TABULAR) {
            level = 2;
        } else {
            level = 1;
        }
        // 谓词列来自 SQL 文本回退时只是猜测，不能给高置信度。
        if (usedFallback) {
            level = 1;
        } else if (table.rowCount() != null) {
            if (table.rowCount() < SMALL_TABLE_ROWS) {
                level = 1;
            } else if (table.rowCount() < MODERATE_TABLE_ROWS && level > 2) {
                level = 2;
            }
        }
        return switch (level) {
            case 3 -> "HIGH";
            case 2 -> "MEDIUM";
            default -> "LOW";
        };
    }

    private static Set<String> ddlColumns(String ddl) {
        Set<String> columns = new LinkedHashSet<>();
        if (StringUtils.isBlank(ddl)) {
            return columns;
        }
        Matcher matcher = DDL_COLUMN.matcher(ddl);
        while (matcher.find()) {
            String column = matcher.group(1);
            if (!DDL_KEYWORDS.contains(column.toUpperCase(Locale.ROOT))) {
                columns.add(column);
            }
        }
        return columns;
    }

    private static boolean containsIgnoreCase(Set<String> values, String target) {
        for (String value : values) {
            if (StringUtils.equalsIgnoreCase(value, target)) {
                return true;
            }
        }
        return false;
    }

}
