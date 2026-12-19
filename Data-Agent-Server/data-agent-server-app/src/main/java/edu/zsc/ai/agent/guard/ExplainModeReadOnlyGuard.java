package edu.zsc.ai.agent.guard;

import edu.zsc.ai.agent.tool.error.AgentToolExecuteException;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import edu.zsc.ai.util.SqlScriptSplitter;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Explain 模式的严格只读守卫。
 *
 * <p>插件 SQL 校验只能保证语句类型是 SELECT，但 MySQL 的
 * {@code SELECT ... FOR UPDATE} 会加锁、{@code SELECT ... INTO OUTFILE} 会写服务器文件，
 * 这些都不属于“严格只读”。守卫先去掉注释和字符串字面量，再检查危险结构，
 * 避免通过注释拼接关键字，或字面量中的关键字造成绕过/误伤。</p>
 *
 * <p>MySQL 以 {@code /*!} 开头的块注释是“可执行注释”，服务端会把里面的内容当作 SQL 执行，
 * 因此不能像普通注释一样丢弃；守卫会保留其内部文本继续参与匹配。</p>
 */
public final class ExplainModeReadOnlyGuard {

    private record Rule(Pattern pattern, String reason) {
    }

    private static final Pattern FOR_UPDATE = Pattern.compile("\\bFOR\\s+UPDATE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FOR_SHARE = Pattern.compile("\\bFOR\\s+SHARE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOCK_IN_SHARE_MODE = Pattern.compile(
            "\\bLOCK\\s+IN\\s+SHARE\\s+MODE\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTO_OUTFILE = Pattern.compile(
            "\\bINTO\\s+(?:OUTFILE|DUMPFILE)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTO_VARIABLE = Pattern.compile("\\bINTO\\s*@", Pattern.CASE_INSENSITIVE);
    private static final Pattern VARIABLE_ASSIGNMENT = Pattern.compile("@[\\w$]+\\s*:=", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIDE_EFFECT_FUNCTION = Pattern.compile(
            "\\b(?:GET_LOCK|RELEASE_LOCK|SLEEP|BENCHMARK|LOAD_FILE)\\s*\\(",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SEQUENCE_NEXTVAL = Pattern.compile("\\bNEXTVAL\\b", Pattern.CASE_INSENSITIVE);

    private static final List<Rule> RULES = List.of(
            new Rule(FOR_UPDATE, "FOR UPDATE 会加行锁"),
            new Rule(FOR_SHARE, "FOR SHARE 会加共享锁"),
            new Rule(LOCK_IN_SHARE_MODE, "LOCK IN SHARE MODE 会加共享锁"),
            new Rule(INTO_OUTFILE, "INTO OUTFILE/DUMPFILE 会写服务器文件"),
            new Rule(INTO_VARIABLE, "SELECT ... INTO @变量 会改变会话状态"),
            new Rule(VARIABLE_ASSIGNMENT, "用户变量赋值会改变会话状态"),
            new Rule(SIDE_EFFECT_FUNCTION,
                    "有副作用的函数调用（GET_LOCK/SLEEP/BENCHMARK/LOAD_FILE）可能加锁、阻塞或读写文件"),
            new Rule(SEQUENCE_NEXTVAL, "NEXTVAL 会推进序列状态")
    );

    private ExplainModeReadOnlyGuard() {
    }

    public static List<String> splitStatements(String sql, ToolNameEnum tool, boolean mysql) {
        try {
            return SqlScriptSplitter.splitReadOnly(sql, mysql);
        } catch (IllegalArgumentException e) {
            throw AgentToolExecuteException.scopeViolation(tool, "解释模式只接受不含 MySQL 可执行注释的语句。");
        }
    }

    /**
     * @param mysql true when the connection is MySQL, where {@code --} is only a comment when
     *              followed by whitespace/control. Treating {@code 1--1} as a comment lets
     *              {@code INTO OUTFILE}/{@code FOR UPDATE} slip past the rules.
     */
    public static void assertAllowed(List<String> sqls, ToolNameEnum tool, boolean mysql) {
        if (sqls == null || sqls.isEmpty()) {
            return;
        }
        for (String sql : sqls) {
            String normalized = stripCommentsAndLiterals(sql, mysql);
            for (Rule rule : RULES) {
                if (rule.pattern().matcher(normalized).find()) {
                    throw AgentToolExecuteException.scopeViolation(tool,
                            "当前为 SQL 解释模式（严格只读），命中只读限制："
                                    + rule.reason() + "。"
                                    + "请改为纯只读查询；需要分析计划时直接使用 explainPlan 工具。");
                }
            }
        }
    }

    /**
     * 去掉注释与字符串/引号标识符，替换为空格，保留长度不敏感的关键字结构。
     * 支持 --、#（MySQL）、块注释、单引号、双引号、反引号，以及反斜杠（MySQL）和双写转义。
     */
    static String stripCommentsAndLiterals(String sql, boolean mysql) {
        if (sql == null || sql.isEmpty()) {
            return "";
        }
        StringBuilder result = new StringBuilder(sql.length());
        int length = sql.length();
        for (int i = 0; i < length; i++) {
            char current = sql.charAt(i);
            char next = i + 1 < length ? sql.charAt(i + 1) : 0;

            boolean dashComment = current == '-' && next == '-'
                    && (!mysql || isCommentWhitespace(i + 2, length, sql));
            if (dashComment || (mysql && current == '#')) {
                while (i < length && sql.charAt(i) != '\n') {
                    i++;
                }
                result.append(' ');
                continue;
            }
            if (current == '/' && next == '*') {
                if (i + 2 < length && sql.charAt(i + 2) == '!') {
                    // MySQL 可执行注释：服务端会执行内部文本，必须保留内容供规则匹配，
                    // 只去掉 "/*!"、可选版本号和结尾的 "*/"。
                    int contentStart = i + 3;
                    while (contentStart < length && Character.isDigit(sql.charAt(contentStart))) {
                        contentStart++;
                    }
                    int end = contentStart;
                    while (end + 1 < length && !(sql.charAt(end) == '*' && sql.charAt(end + 1) == '/')) {
                        end++;
                    }
                    String content = sql.substring(contentStart, Math.min(end, length));
                    result.append(' ').append(stripCommentsAndLiterals(content, mysql)).append(' ');
                    i = Math.min(end + 1, length);
                    continue;
                }
                i += 2;
                while (i + 1 < length && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i++;
                result.append(' ');
                continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                char quote = current;
                i++;
                while (i < length) {
                    char value = sql.charAt(i);
                    if (mysql && value == '\\' && quote != '`') {
                        i += 2;
                        continue;
                    }
                    if (value == quote) {
                        if (i + 1 < length && sql.charAt(i + 1) == quote) {
                            i += 2;
                            continue;
                        }
                        break;
                    }
                    i++;
                }
                result.append(' ');
                continue;
            }
            result.append(current);
        }
        return result.toString();
    }

    /** MySQL only treats {@code --} as a comment when followed by whitespace/control or end of input. */
    private static boolean isCommentWhitespace(int index, int length, String sql) {
        if (index >= length) {
            return true;
        }
        char value = sql.charAt(index);
        return Character.isWhitespace(value) || Character.isISOControl(value);
    }
}
