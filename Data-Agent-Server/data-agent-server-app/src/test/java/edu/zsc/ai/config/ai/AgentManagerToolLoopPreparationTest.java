package edu.zsc.ai.config.ai;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.tool.ToolExecutor;
import edu.zsc.ai.agent.PreparedReActAgent;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.domain.service.agent.prompt.PromptRenderResult;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentManagerToolLoopPreparationTest {

    @Test
    void largeToolResultIsProjectedBeforeNextModelCallAndToolRunsOnce() {
        List<ChatRequest> requests = new ArrayList<>();
        AtomicInteger modelCalls = new AtomicInteger();
        AtomicInteger toolCalls = new AtomicInteger();
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                requests.add(request);
                if (modelCalls.incrementAndGet() == 1) {
                    handler.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.builder().toolExecutionRequests(List.of(
                                    ToolExecutionRequest.builder()
                                            .id("call-large")
                                            .name("largeResult")
                                            .arguments("{}")
                                            .build())).build())
                            .finishReason(FinishReason.STOP)
                            .build());
                    return;
                }
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("done"))
                        .finishReason(FinishReason.STOP)
                        .build());
            }
        };
        ToolSpecification specification = ToolSpecification.builder()
                .name("largeResult")
                .description("Return a large fixture result")
                .parameters(JsonObjectSchema.builder().build())
                .build();
        ToolExecutor executor = (request, memoryId) -> {
            toolCalls.incrementAndGet();
            return "x".repeat(20_000);
        };
        ChatMemoryCompressor compressor = mock(ChatMemoryCompressor.class);
        when(compressor.compressIfNeeded(anyLong(), anyString(), anyList()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        AgentManager manager = manager(model, compressor,
                new AgentToolConfig.ToolBundle(Map.of(specification, executor), Set.of()));
        PreparedReActAgent prepared = manager.reActAgentProvider()
                .getAgent("qwen3.6-max-preview", "zh", AgentModeEnum.AGENT.getCode());
        AtomicReference<ChatResponse> completed = new AtomicReference<>();

        prepared.agent().chat("1:9:qwen3.6-max-preview", "run", dev.langchain4j.invocation.InvocationParameters.from(Map.of()))
                .onCompleteResponse(completed::set)
                .onError(error -> { throw new AssertionError(error); })
                .start();

        assertEquals("done", completed.get().aiMessage().text());
        assertEquals(1, toolCalls.get());
        assertEquals(2, requests.size());
        verify(compressor, times(2)).compressIfNeeded(anyLong(), anyString(), anyList());
        ToolExecutionResultMessage projected = requests.get(1).messages().stream()
                .filter(message -> message instanceof ToolExecutionResultMessage)
                .map(message -> (ToolExecutionResultMessage) message)
                .findFirst()
                .orElseThrow();
        assertEquals("call-large", projected.id());
        assertTrue(projected.text().length() < 20_000);
        assertTrue(projected.text().contains("TRUNCATED"));
    }

    private AgentManager manager(StreamingChatModel model,
                                 ChatMemoryCompressor compressor,
                                 AgentToolConfig.ToolBundle bundle) {
        AgentToolConfig tools = mock(AgentToolConfig.class);
        when(tools.resolveMainTools(any(), any())).thenReturn(List.of());
        when(tools.buildToolBundle(any())).thenReturn(bundle);
        AgentSkillConfig skills = mock(AgentSkillConfig.class);
        when(skills.resolveAvailableSkills(any(), any())).thenReturn(List.of());
        SystemPromptManager prompts = mock(SystemPromptManager.class);
        when(prompts.render(any())).thenReturn(new PromptRenderResult<>("system policy", Map.of(), 2, "test"));
        ModelRuntime runtime = mock(ModelRuntime.class);
        when(runtime.enabled()).thenReturn(false);
        AiModelCatalog catalog = new AiModelCatalog(new AiModelProperties());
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
