package edu.zsc.ai.plugin.model.sql;

import java.util.List;
import java.util.Map;

public record SqlValidationResult(
    boolean valid,
    SqlType sqlType,
    List<SqlError> errors,
    List<String> tables,
    List<String> columns,
    Map<String, String> aliases
) {
    public SqlValidationResult(boolean valid, SqlType sqlType, List<SqlError> errors,
                               List<String> tables, List<String> columns) {
        this(valid, sqlType, errors, tables, columns, Map.of());
    }

    public static SqlValidationResult valid(SqlType sqlType, List<String> tables, List<String> columns) {
        return valid(sqlType, tables, columns, Map.of());
    }

    public static SqlValidationResult valid(SqlType sqlType, List<String> tables, List<String> columns,
                                            Map<String, String> aliases) {
        return new SqlValidationResult(true, sqlType, List.of(), tables, columns,
                aliases == null ? Map.of() : Map.copyOf(aliases));
    }

    public static SqlValidationResult invalid(SqlType sqlType, List<SqlError> errors) {
        return new SqlValidationResult(false, sqlType, errors, List.of(), List.of(), Map.of());
    }

    public static SqlValidationResult typeOnly(SqlType sqlType) {
        return new SqlValidationResult(true, sqlType, List.of(), List.of(), List.of(), Map.of());
    }
}
