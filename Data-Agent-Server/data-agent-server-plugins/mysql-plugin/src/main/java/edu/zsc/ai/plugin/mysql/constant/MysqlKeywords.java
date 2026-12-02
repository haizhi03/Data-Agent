package edu.zsc.ai.plugin.mysql.constant;

import edu.zsc.ai.plugin.model.sql.CompletionFunction;

import java.util.List;

/**
 * Static completion vocabulary for MySQL: keywords and built-in function names.
 *
 * <p>Mirrors the DM plugin's {@code DmKeywords} shape so the MySQL {@code SqlCompleter}
 * exposes the same completion surface (keywords + functions) as DM and DBX.</p>
 */
public final class MysqlKeywords {
    private MysqlKeywords() {}

    /** MySQL keywords offered by the completer, in the casing the editor should insert. */
    public static final List<String> KEYWORDS = List.of(
            // Query structure
            "SELECT", "DISTINCT", "ALL", "FROM", "WHERE", "AND", "OR", "NOT",
            "GROUP", "BY", "HAVING", "ORDER", "ASC", "DESC", "LIMIT", "OFFSET",
            "UNION", "INTERSECT", "EXCEPT",
            // Joins
            "JOIN", "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "OUTER", "ON", "USING", "NATURAL", "STRAIGHT_JOIN",
            // Predicates
            "IN", "EXISTS", "BETWEEN", "LIKE", "IS", "NULL", "ESCAPE", "REGEXP", "RLIKE",
            "CASE", "WHEN", "THEN", "ELSE", "END",
            // Subquery / CTE
            "WITH", "RECURSIVE", "AS", "ANY", "SOME",
            // DML
            "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE", "REPLACE", "TRUNCATE",
            // DDL
            "CREATE", "ALTER", "DROP", "TABLE", "VIEW", "INDEX", "DATABASE", "SCHEMA",
            "FUNCTION", "PROCEDURE", "TRIGGER", "COMMENT",
            "COLUMN", "CONSTRAINT", "PRIMARY", "KEY", "FOREIGN", "REFERENCES", "UNIQUE",
            "CHECK", "DEFAULT", "AUTO_INCREMENT",
            // Transaction
            "COMMIT", "ROLLBACK", "SAVEPOINT", "TRANSACTION", "BEGIN", "START",
            // Permissions
            "GRANT", "REVOKE", "TO", "USER", "ROLE",
            // Misc
            "EXPLAIN", "CALL", "EXECUTE", "FOR", "ROWS", "ONLY",
            "DUAL", "OVER", "PARTITION", "RETURNING", "SHOW", "DESCRIBE", "DESC", "USE", "LOCK", "UNLOCK"
    );

    /** MySQL built-in function names, without parentheses. */
    public static final List<String> FUNCTIONS = List.of(
            // Aggregate
            "COUNT", "SUM", "AVG", "MAX", "MIN", "STDDEV", "STDDEV_POP", "STDDEV_SAMP",
            "VARIANCE", "VAR_POP", "VAR_SAMP", "GROUP_CONCAT", "BIT_AND", "BIT_OR", "BIT_XOR",
            // Numeric
            "ABS", "CEIL", "CEILING", "FLOOR", "ROUND", "TRUNCATE", "MOD", "POWER", "POW", "SQRT",
            "EXP", "LN", "LOG", "LOG2", "LOG10", "SIGN", "RAND", "PI", "GREATEST", "LEAST",
            // String
            "LENGTH", "CHAR_LENGTH", "CHARACTER_LENGTH", "UPPER", "UCASE", "LOWER", "LCASE", "CONCAT",
            "CONCAT_WS", "SUBSTR", "SUBSTRING", "SUBSTRING_INDEX", "INSTR", "LPAD", "RPAD",
            "LTRIM", "RTRIM", "TRIM", "REPLACE", "REVERSE", "REPEAT", "ASCII", "CHAR", "CHR",
            "REGEXP_REPLACE", "REGEXP_SUBSTR", "REGEXP_INSTR", "REGEXP_LIKE", "POSITION", "LOCATE",
            "FIELD", "ELT", "FIND_IN_SET", "HEX", "UNHEX", "BIN", "OCT", "CONV", "FORMAT",
            // Date / time
            "NOW", "SYSDATE", "CURRENT_DATE", "CURRENT_TIMESTAMP", "CURRENT_TIME", "LOCALTIME", "LOCALTIMESTAMP",
            "CURDATE", "CURTIME", "UTC_DATE", "UTC_TIME", "UTC_TIMESTAMP",
            "DATE", "TIME", "YEAR", "MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "WEEK", "WEEKDAY", "DAYOFWEEK",
            "DAYOFMONTH", "DAYOFYEAR", "QUARTER", "LAST_DAY", "DAYNAME", "MONTHNAME",
            "DATE_ADD", "DATE_SUB", "ADDDATE", "SUBDATE", "DATEDIFF", "TIMEDIFF", "TIMESTAMPDIFF",
            "DATE_FORMAT", "TIME_FORMAT", "STR_TO_DATE", "FROM_UNIXTIME", "UNIX_TIMESTAMP",
            "TO_DAYS", "FROM_DAYS", "MAKEDATE", "MAKETIME", "PERIOD_ADD", "PERIOD_DIFF",
            "EXTRACT", "TIMESTAMPADD", "TIMESTAMPDIFF",
            // Conversion
            "CAST", "CONVERT", "BINARY", "JSON_EXTRACT", "JSON_UNQUOTE",
            // Null handling / conditional
            "COALESCE", "NULLIF", "IFNULL", "IF", "ISNULL", "NVL",
            // Analytic / window
            "ROW_NUMBER", "RANK", "DENSE_RANK", "LAG", "LEAD", "FIRST_VALUE", "LAST_VALUE",
            "NTILE", "CUME_DIST", "PERCENT_RANK",
            // System / misc
            "CURRENT_USER", "SESSION_USER", "SYSTEM_USER", "DATABASE", "SCHEMA", "UUID", "UUID_SHORT",
            "VERSION", "CONNECTION_ID", "LAST_INSERT_ID", "FOUND_ROWS", "ROW_COUNT",
            "MD5", "SHA1", "SHA2", "CRC32", "AES_ENCRYPT", "AES_DECRYPT",
            "SLEEP", "BENCHMARK", "GET_LOCK", "RELEASE_LOCK", "INET_ATON", "INET_NTOA", "INET6_ATON", "INET6_NTOA"
    );

    /** Function templates render {@code name(arg)} with a single tab stop, used for hover/signature help. */
    public static List<CompletionFunction> functionTemplates() {
        return FUNCTIONS.stream()
                .map(name -> new CompletionFunction(name, name + "(${1:})", name + "(\u2026)", true))
                .toList();
    }
}
