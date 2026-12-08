package edu.zsc.ai.domain.service.agent.runtimecontext.strategy;

import java.util.List;

import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import edu.zsc.ai.common.constant.PromptConstant;
import edu.zsc.ai.domain.service.agent.prompt.PromptFormatSupport;
import edu.zsc.ai.domain.service.agent.runtimecontext.AbstractRuntimeContextHandler;
import edu.zsc.ai.domain.service.agent.runtimecontext.RuntimeContextAssemblyContext;
import edu.zsc.ai.domain.service.agent.runtimecontext.RuntimeContextSection;

@Component
public class CurrentConversationMemoryStrategy extends AbstractRuntimeContextHandler {

    @Override
    protected RuntimeContextSection targetSection() {
        return RuntimeContextSection.CURRENT_CONVERSATION_MEMORY;
    }

    @Override
    protected String buildContent(RuntimeContextAssemblyContext context) {
        String markdown = context.getMemoryPromptContext().getCurrentConversationMemory();
        if (StringUtils.isBlank(markdown)) {
            return PromptFormatSupport.renderBlock(
                    context.getLanguage(),
                    "当前会话工作记忆：",
                    "当前会话工作记忆：",
                    List.of(PromptConstant.NONE));
        }
        return PromptFormatSupport.title(
                context.getLanguage(),
                "当前会话工作记忆：",
                "当前会话工作记忆：")
                + "\n历史派生状态：没有来源消息 ID 的旧结论按未核实处理；已有来源仅证明当时观察。"
                + "表结构、行数等可变化事实影响当前决策时，先回读来源并重新查询验证。当前用户原文和纠正优先。\n"
                + markdown.strip();
    }
}
