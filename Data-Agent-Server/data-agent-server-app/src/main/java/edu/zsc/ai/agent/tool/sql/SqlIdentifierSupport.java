package edu.zsc.ai.agent.tool.sql;

import org.apache.commons.lang3.StringUtils;

/** SQL 标识符处理：去掉库/表限定和引用符，只保留最后一段名称。 */
public final class SqlIdentifierSupport {

    private SqlIdentifierSupport() {
    }

    public static String stripQualifier(String name) {
        if (StringUtils.isBlank(name)) {
            return name;
        }
        String cleaned = name.replace("`", "").replace("\"", "").trim();
        int dot = cleaned.lastIndexOf('.');
        return dot >= 0 ? cleaned.substring(dot + 1) : cleaned;
    }
}
