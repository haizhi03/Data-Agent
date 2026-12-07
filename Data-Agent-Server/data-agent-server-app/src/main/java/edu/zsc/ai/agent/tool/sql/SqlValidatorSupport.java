package edu.zsc.ai.agent.tool.sql;

import edu.zsc.ai.agent.tool.error.AgentToolExecuteException;
import edu.zsc.ai.common.enums.ai.ToolNameEnum;
import edu.zsc.ai.plugin.capability.SqlValidator;
import edu.zsc.ai.plugin.manager.DefaultPluginManager;
import org.apache.commons.lang3.StringUtils;

/**
 * 解析插件 SQL 校验器。多个工具都需要“取不到校验器就拒绝”的同一段逻辑，
 * 集中在这里，避免每个工具各写一遍 pluginId 判断。
 */
public final class SqlValidatorSupport {

    private SqlValidatorSupport() {
    }

    /** @return 对应插件的校验器；插件不存在或不支持校验时返回 null。 */
    public static SqlValidator find(String pluginId) {
        if (StringUtils.isBlank(pluginId)) {
            return null;
        }
        DefaultPluginManager manager = DefaultPluginManager.getInstance();
        if (!manager.supportsSqlValidationByPluginId(pluginId)) {
            return null;
        }
        return manager.getSqlValidatorByPluginId(pluginId);
    }

    public static SqlValidator require(String pluginId, ToolNameEnum tool, String message) {
        SqlValidator validator = find(pluginId);
        if (validator == null) {
            throw AgentToolExecuteException.preconditionFailed(tool, message);
        }
        return validator;
    }
}
