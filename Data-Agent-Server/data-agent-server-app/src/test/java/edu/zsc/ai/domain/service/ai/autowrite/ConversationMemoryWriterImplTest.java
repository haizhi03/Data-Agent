package edu.zsc.ai.domain.service.ai.autowrite;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.config.ai.AiModelProperties;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.domain.model.dto.request.ai.MemoryMutationRequest;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.service.ai.workingmemory.ConversationWorkingMemoryValidator;
import org.junit.jupiter.api.BeforeEach;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import edu.zsc.ai.config.ai.AiModelCatalog;

import edu.zsc.ai.domain.model.entity.ai.AiMemory;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import edu.zsc.ai.domain.service.ai.MemoryService;
import edu.zsc.ai.domain.service.ai.model.MemoryWriteContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConversationMemoryWriterImplTest {

    private static final String VALID = """
            {"currentTask":{"goal":"查看 player 表","status":"ACTIVE","summary":"等待查询"},
             "activeScope":{"connection":"","database":"","schema":"","primaryObjects":[],"scopeConfidence":"WORKING"},
             "resolvedMilestones":[],"highPriorityCandidates":[],"userConfirmedFacts":[],
             "verifiedFindings":[],"decisionPriorities":[],"openQuestions":[]}
            """;
    @Mock private MemoryService memoryService;
    @Mock private ChatModel model;
    @Mock private ModelRuntime runtime;
    private ConversationMemoryWriterImpl writer;

    @BeforeEach
    void setUp() {
        AiModelCatalog catalog = new AiModelCatalog(new AiModelProperties());
        catalog.initialize();
        writer = new ConversationMemoryWriterImpl(catalog, memoryService, runtime,
                Map.of(catalog.defaultModelName(), model), new RequestContextPreparer(),
                new ConversationWorkingMemoryValidator());
    }

    @Test
    void writeMemory_includesStructuredToolEvidenceAndLongMessageTail() {
        String correction = "末尾纠正：只统计已支付订单，排除取消订单";
        List<StoredChatMessage> messages = List.of(
                message(11L, "USER", UserMessage.from("开头约束：使用中文。" + "中间明细".repeat(1500) + correction)),
                message(12L, "AI", AiMessage.builder()
                        .text("我已经成功执行查询")
                        .toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                                .id("call-1")
                                .name("executeSelectSql")
                                .arguments("{\"sql\":\"select count(*) from orders\"}")
                                .build()))
                        .build()),
                message(13L, "TOOL_EXECUTION_RESULT", ToolExecutionResultMessage.builder()
                        .id("call-1")
                        .toolName("executeSelectSql")
                        .text("permission denied")
                        .isError(true)
                        .build()));
        givenWriter(messages);

        writer.writeMemory(context(messages), 9L, 42L);

        String instruction = capturedInstruction();
        assertTrue(instruction.contains("source_message_id=11"));
        assertTrue(instruction.contains("source_message_id=12"));
        assertTrue(instruction.contains("source_message_id=13"));
        assertTrue(instruction.contains("tool_call_id=call-1"));
        assertTrue(instruction.contains("tool_result_id=call-1"));
        assertTrue(instruction.contains("status=ERROR"));
        assertTrue(instruction.contains("permission denied"));
        assertTrue(instruction.contains("开头约束：使用中文"));
        assertTrue(instruction.contains(correction));
        assertTrue(instruction.contains("AI 文本只是模型自述"));
        assertTrue(instruction.contains("不能单独作为 verifiedFindings 的已验证工具事实"));
    }

    @Test
    void writeMemory_boundsTotalEvidenceAndRetainsNewestCorrection() {
        List<StoredChatMessage> messages = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            String suffix = i == 30 ? "最新末尾纠正：改用 revenue_daily" : "旧消息末尾" + i;
            messages.add(message((long) i, "USER",
                    UserMessage.from("消息" + i + "开头" + "很长的证据".repeat(2500) + suffix)));
        }
        givenWriter(messages);

        writer.writeMemory(context(messages), 9L, 42L);

        String instruction = capturedInstruction();
        assertTrue(instruction.length() < 30000, "evidence prompt must have a fixed total budget");
        assertTrue(instruction.contains("最新末尾纠正：改用 revenue_daily"));
        assertTrue(instruction.contains("source_message_id=1 role=USER"));
        for (int id = 1; id <= 30; id++) assertTrue(instruction.contains("source_message_id=" + id + " role=USER"));
    }

    @Test
    void writeMemory_passesSourceBoundaryAndSnapshotForConditionalPersistence() {
        List<StoredChatMessage> messages = List.of(message(11L, "USER", UserMessage.from("继续")));
        LocalDateTime snapshot = LocalDateTime.of(2026, 11, 12, 10, 15, 30);
        givenWriter(messages);

        writer.writeMemory(new MemoryWriteContext(messages, List.of(), false, 0, 11L, snapshot), 9L, 42L);

        ArgumentCaptor<MemoryMutationRequest> request = ArgumentCaptor.forClass(MemoryMutationRequest.class);
        verify(memoryService).mutateAgentMemory(request.capture());
        assertEquals(11L, request.getValue().getExpectedProcessedMessageId());
        assertEquals(snapshot.toString(), request.getValue().getExpectedWorkingMemoryUpdatedAt());
        assertFalse(request.getValue().getExpectedWorkingMemoryAbsent());
    }

    @Test
    void runtimeUsesConfiguredMemoryWriterModelAndWindow() {
        var config = mock(edu.zsc.ai.config.ai.model.ResolvedModelConfig.class);
        when(config.maxContextTokens()).thenReturn(32_000);
        when(runtime.enabled()).thenReturn(true);
        when(runtime.chat(edu.zsc.ai.config.ai.model.ModelPurpose.MEMORY_WRITER)).thenReturn(model);
        when(runtime.currentRun()).thenReturn(new edu.zsc.ai.config.ai.model.ModelRunSnapshot(
                Map.of(edu.zsc.ai.config.ai.model.ModelPurpose.MEMORY_WRITER, config), 64));
        givenWriter(evidence());
        writer.writeMemory(context(evidence()), 9L, 42L);
        verify(runtime).chat(edu.zsc.ai.config.ai.model.ModelPurpose.MEMORY_WRITER);
        verify(memoryService).mutateAgentMemory(any());
    }

    @Test
    void invalidJsonGetsOneRepairWithoutTools() {
        when(model.chat(any(ChatRequest.class))).thenReturn(response("bad JSON"), response(VALID));
        writer.writeMemory(context(evidence()), 9L, 42L);
        ArgumentCaptor<ChatRequest> calls = ArgumentCaptor.forClass(ChatRequest.class);
        verify(model, times(2)).chat(calls.capture());
        assertTrue(calls.getAllValues().stream().allMatch(r -> r.toolSpecifications() == null || r.toolSpecifications().isEmpty()));
        assertTrue(((UserMessage) calls.getAllValues().get(1).messages().get(1)).singleText().contains("上次输出校验失败"));
        verify(memoryService).mutateAgentMemory(any());
    }

    @Test
    void invalidDraftStopsAfterOneRepairWithoutSaving() {
        when(model.chat(any(ChatRequest.class))).thenReturn(response(VALID.replace("ACTIVE", "INVALID")));
        assertThrows(IllegalStateException.class, () -> writer.writeMemory(context(evidence()), 9L, 42L));
        verify(model, times(2)).chat(any(ChatRequest.class));
        verify(memoryService, never()).mutateAgentMemory(any());
    }

    @Test
    void networkFailureDoesNotRetryWholePipeline() {
        when(model.chat(any(ChatRequest.class))).thenThrow(new IllegalStateException("network error"));
        assertThrows(IllegalStateException.class, () -> writer.writeMemory(context(evidence()), 9L, 42L));
        verify(model).chat(any(ChatRequest.class));
        verify(memoryService, never()).mutateAgentMemory(any());
    }

    @Test
    void saveConflictDoesNotRegenerate() {
        givenWriter(evidence());
        when(memoryService.mutateAgentMemory(any())).thenThrow(BusinessException.badRequest("stale source"));
        assertThrows(BusinessException.class, () -> writer.writeMemory(context(evidence()), 9L, 42L));
        verify(model).chat(any(ChatRequest.class));
        verify(memoryService).mutateAgentMemory(any());
    }

    @Test
    void truncatedResponseDoesNotPersistOrStartToolLoop() {
        when(model.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder()
                .aiMessage(AiMessage.from(VALID)).finishReason(FinishReason.LENGTH).build());
        assertThrows(IllegalStateException.class, () -> writer.writeMemory(context(evidence()), 9L, 42L));
        verify(model).chat(any(ChatRequest.class));
        verify(memoryService, never()).mutateAgentMemory(any());
    }

    @Test
    void validatedDraftIsSavedOnceWithExistingMemoryAsBackground() {
        givenWriter(evidence());
        when(memoryService.getConversationWorkingMemory(42L, 9L))
                .thenReturn(AiMemory.builder().content("旧目标：查看订单").build());
        writer.writeMemory(context(evidence()), 9L, 42L);
        assertTrue(capturedInstruction().contains("旧目标：查看订单"));
        ArgumentCaptor<MemoryMutationRequest> request = ArgumentCaptor.forClass(MemoryMutationRequest.class);
        verify(memoryService).mutateAgentMemory(request.capture());
        assertTrue(request.getValue().getContent().startsWith("{"));
        assertEquals("CONVERSATION_WORKING_MEMORY", request.getValue().getSubType());
        assertTrue(request.getValue().getExpectedWorkingMemoryAbsent());
        verify(model).chat(any(ChatRequest.class));
    }

    private List<StoredChatMessage> evidence() {
        return List.of(message(11L, "USER", UserMessage.from("看看有关 player 的表")));
    }

    private ChatResponse response(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).finishReason(FinishReason.STOP).build();
    }

    private void givenWriter(List<StoredChatMessage> messages) {
        when(model.chat(any(ChatRequest.class))).thenReturn(response(VALID));
    }

    private MemoryWriteContext context(List<StoredChatMessage> messages) {
        return new MemoryWriteContext(messages, List.of(), false, 0,
                messages.get(messages.size() - 1).getId(), null);
    }

    private String capturedInstruction() {
        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(model).chat(request.capture());
        return ((UserMessage) request.getValue().messages().get(1)).singleText();
    }

    private StoredChatMessage message(Long id, String role, Object chatMessage) {
        return StoredChatMessage.builder()
                .id(id)
                .role(role)
                .data(StoredChatMessageCodec.serialize((dev.langchain4j.data.message.ChatMessage) chatMessage))
                .build();
    }
}
