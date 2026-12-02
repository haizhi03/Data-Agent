package edu.zsc.ai.config.ai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import edu.zsc.ai.agent.PreparedReActAgent;
import edu.zsc.ai.agent.ReActAgent;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.common.enums.ai.AgentTypeEnum;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.domain.service.agent.prompt.PromptRenderResult;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentManagerContextPreparationTest {

    @Test
    void mainAgentPreparesActualModelRequestThroughCompressorAndBudget() {
        AtomicReference<ChatRequest> captured = new AtomicReference<>();
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                captured.set(request);
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("ok"))
                        .finishReason(FinishReason.STOP)
                        .build());
            }
        };
        ChatMemoryCompressor compressor = mock(ChatMemoryCompressor.class);
        when(compressor.compressIfNeeded(anyLong(), anyString(), anyList()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        AgentManager manager = manager(model, compressor);

        PreparedReActAgent prepared = manager.reActAgentProvider()
                .getAgent("qwen3.6-max-preview", "zh", AgentModeEnum.AGENT.getCode());
        ReActAgent agent = prepared.agent();
        AtomicReference<ChatResponse> completed = new AtomicReference<>();
        agent.chat("1:9:qwen3.6-max-preview", "当前用户请求", dev.langchain4j.invocation.InvocationParameters.from(Map.of()))
                .onCompleteResponse(completed::set)
                .onError(error -> { throw new AssertionError(error); })
                .start();

        assertEquals("ok", completed.get().aiMessage().text());
        verify(compressor).compressIfNeeded(anyLong(), anyString(), anyList());
        assertTrue(captured.get().messages().stream()
                .anyMatch(message -> message instanceof UserMessage user
                        && user.singleText().contains("当前用户请求")));
    }

    private AgentManager manager(StreamingChatModel model, ChatMemoryCompressor compressor) {
        AgentToolConfig tools = mock(AgentToolConfig.class);
        when(tools.resolveMainTools(any(), any())).thenReturn(List.of());
        when(tools.buildToolBundle(any())).thenReturn(new AgentToolConfig.ToolBundle(Map.of(), Set.of()));
        AgentSkillConfig skills = mock(AgentSkillConfig.class);
        when(skills.resolveAvailableSkills(any(), any())).thenReturn(List.of());
        SystemPromptManager prompts = mock(SystemPromptManager.class);
        when(prompts.render(any())).thenReturn(new PromptRenderResult<>("system policy", Map.of(), 2, "test"));
        ModelRuntime runtime = mock(ModelRuntime.class);
        when(runtime.enabled()).thenReturn(false);
        AiModelProperties properties = new AiModelProperties();
        AiModelCatalog catalog = new AiModelCatalog(properties);
        catalog.initialize();
        return new AgentManager(
                memoryId -> MessageWindowChatMemory.builder().id(memoryId).maxMessages(20).build(),
                tools,
                Map.of("qwen3.6-max-preview", model),
                List.of(),
                skills,
                prompts,
                new TerminalToolResultPolicy(),
                runtime,
                compressor,
                new RequestContextPreparer(),
                catalog, passthroughErQueryFocusInjector());
    }

    private static ErQueryFocusModelInjector passthroughErQueryFocusInjector() {
        ErQueryFocusModelInjector injector = mock(ErQueryFocusModelInjector.class);
        when(injector.inject(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return injector;
    }
}
