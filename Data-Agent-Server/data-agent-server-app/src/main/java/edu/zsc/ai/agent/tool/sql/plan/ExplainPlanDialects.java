package edu.zsc.ai.agent.tool.sql.plan;

import org.apache.commons.lang3.StringUtils;

import java.util.Locale;

/** 根据连接的实际 dbType/pluginId 选择方言策略。 */
public final class ExplainPlanDialects {

    private ExplainPlanDialects() {
    }

    public static ExplainPlanDialect resolve(String dbType, String pluginId) {
        String db = StringUtils.defaultString(dbType).toLowerCase(Locale.ROOT);
        if (db.contains("mysql")) {
            return MySqlExplainPlanDialect.INSTANCE;
        }
        if (db.equals("dm") || db.contains("dameng")) {
            return DmExplainPlanDialect.INSTANCE;
        }
        String plugin = StringUtils.defaultString(pluginId).toLowerCase(Locale.ROOT);
        if (plugin.contains("mysql")) {
            return MySqlExplainPlanDialect.INSTANCE;
        }
        if (plugin.contains("dm")) {
            return DmExplainPlanDialect.INSTANCE;
        }
        return DefaultExplainPlanDialect.INSTANCE;
    }
}
