package edu.zsc.ai.config.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.tool.ToolExecutor;
import edu.zsc.ai.agent.memory.ChatMemoryCompressor;
import edu.zsc.ai.agent.memory.context.ConservativeTokenEstimator;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.agent.tool.AgentToolTracker;
import edu.zsc.ai.common.enums.ai.AgentModeEnum;
import edu.zsc.ai.config.ai.model.*;
import edu.zsc.ai.context.AgentRequestContext;
import edu.zsc.ai.context.AgentRequestContextInfo;
import edu.zsc.ai.domain.event.ChatCompletedEvent;
import edu.zsc.ai.domain.service.agent.ChatSession;
import edu.zsc.ai.domain.service.agent.ChatStreamBridge;
import edu.zsc.ai.domain.service.agent.SseEmitterRegistry;
import edu.zsc.ai.domain.service.agent.prompt.PromptRenderResult;
import edu.zsc.ai.domain.service.agent.systemprompt.SystemPromptManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatContextUsageIntegrationTest {
    @AfterEach void clearContext() { AgentRequestContext.clear(); }

    @Test
    void toolLoopReportsLatestContextAndSelectedWindowSeparatelyFromCumulativeUsage() throws Exception {
        List<ChatRequest> requests = new ArrayList<>();
        StreamingChatModel model = new StreamingChatModel() {
            @Override public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                requests.add(request);
                AiMessage message = requests.size() == 1
                        ? AiMessage.builder().toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                            .id("call-1").name("echo").arguments("{}").build())).build()
                        : AiMessage.from("finished");
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(message)
                        .finishReason(FinishReason.STOP).tokenUsage(new TokenUsage(50_000, 100)).build());
            }
        };
        ResolvedModelConfig selected = mock(ResolvedModelConfig.class);
        when(selected.maxContextTokens()).thenReturn(64_000);
        ModelRunSnapshot run = new ModelRunSnapshot(Map.of(ModelPurpose.MAIN_CHAT, selected), 64);
        run.recordContextTokens(ModelPurpose.MEMORY_WRITER, 900_000);
        AgentRequestContextInfo context = AgentRequestContextInfo.builder().modelRunSnapshot(run).build();
        AgentRequestContext.set(context);

        ToolSpecification tool = ToolSpecification.builder().name("echo")
                .parameters(JsonObjectSchema.builder().build()).build();
        ToolExecutor executor = (request, memoryId) -> "tool evidence";
        AgentToolConfig tools = mock(AgentToolConfig.class);
        when(tools.resolveMainTools(any(), any())).thenReturn(List.of());
        when(tools.buildToolBundle(any())).thenReturn(new AgentToolConfig.ToolBundle(Map.of(tool, executor), Set.of()));
        AgentSkillConfig skills = mock(AgentSkillConfig.class);
        when(skills.resolveAvailableSkills(any(), any())).thenReturn(List.of());
        SystemPromptManager prompts = mock(SystemPromptManager.class);
        when(prompts.render(any())).thenReturn(new PromptRenderResult<>("system policy", Map.of(), 2, "test"));
        ModelRuntime runtime = mock(ModelRuntime.class);
        ChatMemoryCompressor compressor = mock(ChatMemoryCompressor.class);
        when(compressor.compressIfNeeded(anyLong(), anyString(), anyList())).thenAnswer(call -> call.getArgument(2));
        AiModelCatalog catalog = new AiModelCatalog(new AiModelProperties());
        catalog.initialize();
        AgentManager manager = new AgentManager(
                id -> MessageWindowChatMemory.builder().id(id).maxMessages(20).build(), tools,
                Map.of("selected", model), List.of(), skills, prompts, new TerminalToolResultPolicy(),
                runtime, compressor, new RequestContextPreparer(), catalog, passthroughErQueryFocusInjector());
        var agent = manager.reActAgentProvider().getAgent("selected", "zh", AgentModeEnum.AGENT.getCode()).agent();
        ChatSession session = new ChatSession("selected", AgentModeEnum.AGENT, agent, "1:9:selected", "run",
                InvocationParameters.from(Map.of()), 9L, null, context);
        AtomicReference<ChatCompletedEvent> completed = new AtomicReference<>();
        ChatStreamBridge bridge = new ChatStreamBridge(new SseEmitterRegistry(), event -> {
            if (event instanceof ChatCompletedEvent chat) completed.set(chat);
        }, compressor);

        var blocks = bridge.bridge(session, new AgentToolTracker()).collectList().block(Duration.ofSeconds(5));
        assertNotNull(blocks);
        assertEquals(2, requests.size());
        var metadata = new ObjectMapper().readTree(blocks.stream().filter(block -> block.isDone())
                .findFirst().orElseThrow().getData());
        var meter = new ConservativeTokenEstimator();
        ChatRequest lastRequest = requests.get(1);
        int expected = meter.estimateMessages(lastRequest.messages())
                + meter.estimateToolSpecifications(lastRequest.toolSpecifications())
                + meter.estimateMessage(AiMessage.from("finished"));
        assertEquals(100_200, metadata.path("totalTokens").asInt());
        assertEquals(expected, metadata.path("contextTokens").asInt());
        assertEquals(64_000, metadata.path("maxContextTokens").asInt());
        assertEquals(expected, completed.get().getContextTokens());
        assertTrue(metadata.path("contextTokensEstimated").asBoolean());
        assertEquals(900_000, run.contextTokens(ModelPurpose.MEMORY_WRITER));
    }

    private static ErQueryFocusModelInjector passthroughErQueryFocusInjector() {
        ErQueryFocusModelInjector injector = mock(ErQueryFocusModelInjector.class);
        when(injector.inject(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return injector;
    }
}
