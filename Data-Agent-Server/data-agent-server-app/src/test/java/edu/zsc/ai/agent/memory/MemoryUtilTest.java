package edu.zsc.ai.agent.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import edu.zsc.ai.common.constant.UserPromptTagConstant;

class MemoryUtilTest {

    @Test
    void stripInjectedWrapper_supportsModernPromptTemplateWithoutRuntimeWrapper() {
        String wrapped = """
                %s
                today: 2026-03-18
                timezone: Asia/Shanghai
                %s

                %s
                show me the current memory design
                %s
                """.formatted(
                UserPromptTagConstant.SYSTEM_CONTEXT_OPEN,
                UserPromptTagConstant.SYSTEM_CONTEXT_CLOSE,
                UserPromptTagConstant.TASK_OPEN,
                UserPromptTagConstant.TASK_CLOSE);

        assertEquals("show me the current memory design", MemoryUtil.stripInjectedWrapper(wrapped));
    }

    @Test
    void stripInjectedWrapper_supportsLegacyUserQuestionWrapper() {
        String wrapped = """
                %s
                today: 2026-03-18
                timezone: Asia/Shanghai
                %s

                %s
                show me the legacy wrapped task
                %s
                """.formatted(
                UserPromptTagConstant.SYSTEM_CONTEXT_OPEN,
                UserPromptTagConstant.SYSTEM_CONTEXT_CLOSE,
                UserPromptTagConstant.USER_QUESTION_OPEN,
                UserPromptTagConstant.USER_QUESTION_CLOSE);

        assertEquals("show me the legacy wrapped task", MemoryUtil.stripInjectedWrapper(wrapped));
    }

    @Test
    void stripInjectedWrapper_returnsOnlyOriginalInputFromRenderedRuntimeContext() {
        String wrapped = """
                <系统上下文 purpose="运行时环境">
                今天：2026-11-12
                </系统上下文>

                <当前会话记忆>旧范围：staging_orders</当前会话记忆>

                ---
                当前用户原文（唯一当前任务事实与范围，优先于上述派生上下文）：
                改用 orders""";

        assertEquals("改用 orders", MemoryUtil.stripInjectedWrapper(wrapped));
    }

    @Test
    void stripInjectedWrapper_returnsOriginalTextWhenNoNewWrapperExists() {
        String wrapped = """
                <memory_context>
                - [M1][PREFERENCE][0.9000] prefer concise output
                </memory_context>

                explain the current flow
                """;

        assertEquals(wrapped, MemoryUtil.stripInjectedWrapper(wrapped));
    }
}
