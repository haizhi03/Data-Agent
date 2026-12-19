package edu.zsc.ai.util;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits SQL at statement boundaries while preserving the text sent to the database.
 */
public final class SqlScriptSplitter {

    private enum Mode {
        QUERY, READ_ONLY, IMPORT
    }

    private SqlScriptSplitter() {
    }

    public static List<String> split(String script, boolean mysql) {
        return split(script, mysql, Mode.QUERY);
    }

    public static List<String> splitReadOnly(String script, boolean mysql) {
        return split(script, mysql, Mode.READ_ONLY);
    }

    /** Import checks the first SQL word and has historically discarded comments. */
    public static List<String> splitForImport(String script, boolean mysql) {
        return split(script, mysql, Mode.IMPORT);
    }

    private static List<String> split(String script, boolean mysql, Mode mode) {
        List<String> statements = new ArrayList<>();
        if (script == null || script.isBlank()) {
            return statements;
        }
        StringBuilder current = new StringBuilder();
        boolean preserveComments = mode != Mode.IMPORT;
        int length = script.length();
        boolean hasSql = false;
        int i = 0;
        while (i < length) {
            char c = script.charAt(i);
            boolean dashComment = script.startsWith("--", i)
                    && ((!mysql && preserveComments) || isCommentDelimiter(script, i + 2));
            if (dashComment || (c == '#' && (mysql || !preserveComments))) {
                int end = i + 1;
                while (end < length && script.charAt(end) != '\n' && script.charAt(end) != '\r') {
                    end++;
                }
                if (preserveComments) {
                    current.append(script, i, end);
                }
                i = end;
            } else if (script.startsWith("/*", i)) {
                int end = script.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
                boolean executableComment = mysql && script.startsWith("/*!", i);
                if (executableComment && mode == Mode.READ_ONLY) {
                    throw new IllegalArgumentException("MySQL executable comments are unsupported in read-only SQL");
                }
                if (preserveComments) {
                    current.append(script, i, end);
                    hasSql |= executableComment;
                } else {
                    current.append(' ');
                }
                i = end;
            } else if (c == '\'' || c == '"' || c == '`') {
                int end = quotedEnd(script, i + 1, c, mysql);
                current.append(script, i, end);
                hasSql = true;
                i = end;
            } else if (c == ';') {
                if (hasSql) {
                    statements.add(current.toString().trim());
                }
                current.setLength(0);
                hasSql = false;
                i++;
            } else {
                current.append(c);
                hasSql |= !Character.isWhitespace(c);
                i++;
            }
        }
        if (hasSql) {
            statements.add(current.toString().trim());
        }
        return statements;
    }

    private static boolean isCommentDelimiter(String script, int index) {
        return index >= script.length() || Character.isWhitespace(script.charAt(index))
                || Character.isISOControl(script.charAt(index));
    }

    private static int quotedEnd(String script, int index, char quote, boolean mysql) {
        while (index < script.length()) {
            char current = script.charAt(index++);
            if (mysql && current == '\\' && index < script.length()) {
                index++;
            } else if (current == quote) {
                if (index >= script.length() || script.charAt(index) != quote) {
                    break;
                }
                index++;
            }
        }
        return index;
    }
}
