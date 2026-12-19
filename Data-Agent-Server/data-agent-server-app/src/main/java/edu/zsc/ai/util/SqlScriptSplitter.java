package edu.zsc.ai.util;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a SQL script into statements on semicolons that sit outside quotes and comments.
 * MySQL string literals additionally honor backslash escapes.
 */
public final class SqlScriptSplitter {

    private SqlScriptSplitter() {
    }

    public static List<String> split(String script, boolean mysql) {
        List<String> statements = new ArrayList<>();
        if (script == null || script.isBlank()) {
            return statements;
        }
        StringBuilder current = new StringBuilder();
        int n = script.length();
        int i = 0;
        while (i < n) {
            char c = script.charAt(i);
            boolean dashComment = c == '-' && i + 1 < n && script.charAt(i + 1) == '-'
                    && (!mysql || i + 2 >= n || Character.isWhitespace(script.charAt(i + 2)));
            if (dashComment) {
                // Line comment: skip up to (not including) the line break.
                while (i < n && script.charAt(i) != '\n') {
                    i++;
                }
            } else if (mysql && c == '#') {
                while (i < n && script.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && script.charAt(i + 1) == '*') {
                // Block comment: replace with a space to keep tokens separated.
                current.append(' ');
                int end = script.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (c == '\'' || c == '"' || c == '`') {
                // Quoted string or identifier: copy verbatim honoring escapes.
                current.append(c);
                i++;
                while (i < n) {
                    char ch = script.charAt(i);
                    current.append(ch);
                    i++;
                    if (mysql && ch == '\\' && i < n) {
                        current.append(script.charAt(i));
                        i++;
                        continue;
                    }
                    if (ch == c) {
                        if (i + 1 < n && script.charAt(i + 1) == c) {
                            current.append(c);
                            i++;
                            continue;
                        }
                        break;
                    }
                }
            } else if (c == ';') {
                String stmt = current.toString().trim();
                if (!stmt.isEmpty()) {
                    statements.add(stmt);
                }
                current.setLength(0);
                i++;
            } else {
                current.append(c);
                i++;
            }
        }
        String tail = current.toString().trim();
        if (!tail.isEmpty()) {
            statements.add(tail);
        }
        return statements;
    }
}
