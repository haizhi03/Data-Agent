package edu.zsc.ai.config.ai.model;

import edu.zsc.ai.common.enums.ai.AgentModeEnum;

public enum ModelPurpose {
    MAIN_CHAT, EXPLAIN, EXPLORER, PLANNER, COMPRESSION, MEMORY_WRITER;

    public static ModelPurpose forMainAgent(AgentModeEnum mode) {
        return mode == AgentModeEnum.EXPLAIN ? EXPLAIN : MAIN_CHAT;
    }
}
