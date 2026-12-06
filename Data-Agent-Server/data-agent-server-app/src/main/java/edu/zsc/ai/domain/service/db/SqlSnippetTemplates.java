package edu.zsc.ai.domain.service.db;

import edu.zsc.ai.domain.model.entity.db.SqlSnippet;

import java.util.List;

/**
 * Built-in SQL snippet templates and their dialect-specific variants.
 *
 * <p>Mirrors DBX's built-in snippet catalogue. Only {@code sel} (row limit) and
 * {@code at} (add column) vary by dialect, matching the differences DBX documents
 * ("choosing the appropriate row-limit or ALTER TABLE syntax"). Every other
 * built-in keeps a single portable body.</p>
 *
 * @author Data-Agent
 */
public final class SqlSnippetTemplates {

    private SqlSnippetTemplates() {
    }

    /** Default row limit for the built-in {@code sel} snippet. */
    static final int DEFAULT_SELECT_ROW_LIMIT = 100;

    /** Built-in catalogue: {@code {triggerKey, name, template}}. */
    private static final String[][] DEFAULT_TEMPLATES = {
            {"sel", "select *", "SELECT ${2:*}\nFROM ${1:table}\nLIMIT " + DEFAULT_SELECT_ROW_LIMIT + ";"},
            {"ins", "insert into", "INSERT INTO ${1:table} (${2:columns})\nVALUES (${3:values});"},
            {"upd", "update set", "UPDATE ${1:table}\nSET ${2:column} = ${3:value}\nWHERE ${4:condition};"},
            {"cte", "common table expression", "WITH ${1:name} AS (\n  SELECT ${2:columns}\n  FROM ${3:table}\n)\nSELECT *\nFROM ${1:name};"},
            {"join", "join", "JOIN ${1:table} ON ${2:left} = ${3:right}"},
            {"case", "case when", "CASE\n  WHEN ${1:condition} THEN ${2:value}\n  ELSE ${3:default}\nEND"},
            {"ct", "create table", "CREATE TABLE ${1:table} (\n  ${2:column} ${3:type}\n);"},
            {"ex", "exists", "EXISTS (\n  SELECT 1\n  FROM ${1:table}\n  WHERE ${2:condition}\n)"},
            {"nex", "not exists", "NOT EXISTS (\n  SELECT 1\n  FROM ${1:table}\n  WHERE ${2:condition}\n)"},
            {"at", "alter table add column", "ALTER TABLE ${1:table}\nADD COLUMN ${2:column} ${3:type};"},
            {"ci", "create index", "CREATE INDEX ${1:idx_name}\nON ${2:table} (${3:column});"},
    };

    /** The built-in catalogue resolved for the given dialect, preserving declaration order. */
    public static List<SqlSnippet> defaults(String dbTypeCode) {
        String dbType = normalize(dbTypeCode);
        return java.util.Arrays.stream(DEFAULT_TEMPLATES).map(template -> {
            SqlSnippet snippet = new SqlSnippet();
            snippet.setTriggerKey(template[0]);
            snippet.setName(template[1]);
            snippet.setTemplate(resolveBody(template[0], template[2], dbType));
            snippet.setEnabled(true);
            snippet.setSortOrder(0);
            return snippet;
        }).toList();
    }

    /**
     * Resolve a built-in template body for the active dialect. Custom snippets are
     * never passed here — this is only for the built-in catalogue.
     */
    static String resolveBody(String triggerKey, String defaultBody, String dbType) {
        if ("sel".equals(triggerKey)) {
            return isDameng(dbType)
                    ? "SELECT ${2:*}\nFROM ${1:table}\nWHERE ROWNUM <= " + DEFAULT_SELECT_ROW_LIMIT + ";"
                    : defaultBody;
        }
        if ("at".equals(triggerKey)) {
            return isDameng(dbType)
                    ? "ALTER TABLE ${1:table}\nADD (${2:column} ${3:type});"
                    : defaultBody;
        }
        return defaultBody;
    }

    private static boolean isDameng(String dbType) {
        return "dm".equalsIgnoreCase(dbType) || "dameng".equalsIgnoreCase(dbType);
    }

    private static String normalize(String dbTypeCode) {
        return dbTypeCode == null ? "mysql" : dbTypeCode.trim();
    }
}
