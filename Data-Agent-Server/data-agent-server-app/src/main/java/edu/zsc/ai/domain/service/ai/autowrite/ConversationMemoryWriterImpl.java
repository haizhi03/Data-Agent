package edu.zsc.ai.domain.service.ai.autowrite;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.output.FinishReason;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.zsc.ai.agent.memory.context.ContextBudget;
import edu.zsc.ai.agent.memory.context.RequestContextPreparer;
import edu.zsc.ai.config.ai.AiModelCatalog;
import edu.zsc.ai.config.ai.PromptConfig;
import edu.zsc.ai.config.ai.model.ModelPurpose;
import edu.zsc.ai.config.ai.model.ModelRuntime;
import edu.zsc.ai.domain.model.entity.ai.AiMemory;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.service.ai.MemoryService;
import edu.zsc.ai.domain.service.ai.model.MemoryWriteContext;
import edu.zsc.ai.domain.model.dto.request.ai.MemoryMutationRequest;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.service.ai.workingmemory.ConversationWorkingMemoryDraft;
import edu.zsc.ai.domain.service.ai.workingmemory.ConversationWorkingMemoryValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ConversationMemoryWriterImpl implements ConversationMemoryWriter {

    private static final int MAX_MESSAGE_CHARS = 3000;
    private static final int MAX_TOTAL_EVIDENCE_CHARS = 24000;
    private static final int MAX_GENERATION_ATTEMPTS = 2;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final AiModelCatalog aiModelCatalog;
    private final MemoryService memoryService;
    private final ModelRuntime modelRuntime;
    private final Map<String, ChatModel> chatModelsByName;
    private final RequestContextPreparer requestContextPreparer;
    private final ConversationWorkingMemoryValidator validator;

    @Override
    public void writeMemory(MemoryWriteContext context, Long conversationId, Long userId) {
        boolean runtimeEnabled = modelRuntime.enabled();
        String modelName = aiModelCatalog.defaultModelName();
        ChatModel model = runtimeEnabled ? modelRuntime.chat(ModelPurpose.MEMORY_WRITER) : chatModelsByName.get(modelName);
        if (model == null) throw new IllegalStateException("Memory extraction model is unavailable");
        ContextBudget budget = runtimeEnabled
                ? ContextBudget.forModel(modelRuntime.currentRun().model(ModelPurpose.MEMORY_WRITER))
                : ContextBudget.forLegacyModel(aiModelCatalog.resolve(modelName).getMaxContextTokens());
        AiMemory previous = memoryService.getConversationWorkingMemory(userId, conversationId);
        String instruction = buildInstruction(context);
        if (previous != null && StringUtils.isNotBlank(previous.getContent())) {
            String priority = "MANUAL".equals(previous.getSourceType())
                    ? "用户手工编辑的工作记忆，编辑时间=" + previous.getUpdatedAt()
                      + "。早于该编辑时间的历史只补充证据，不覆盖手工明确的口径；更晚的用户纠正优先。"
                    : "已有工作记忆（派生背景，按消息时间合并新证据）：";
            instruction += "\n\n" + priority + "\n" + projectBody(StringUtils.defaultIfBlank(previous.getWorkingMemoryJson(), previous.getContent()), 6000);
        }
        String system = PromptConfig.loadClassPathResource("prompt/memory-extraction.md");
        String repair = "";
        ConversationWorkingMemoryDraft draft = null;
        for (int attempt = 1; attempt <= MAX_GENERATION_ATTEMPTS; attempt++) {
            long started = System.nanoTime();
            ChatRequest request = requestContextPreparer.prepare(ChatRequest.builder()
                    .messages(SystemMessage.from(system), UserMessage.from(instruction + repair)).build(), budget);
            // One plain model call, without tools or an autonomous repair loop.
            var response = model.chat(request);
            log.info("[MemAutoWrite] generation conversationId={} attempt={} elapsedMs={}",
                    conversationId, attempt, (System.nanoTime() - started) / 1_000_000);
            if (response == null || response.aiMessage() == null || response.finishReason() != FinishReason.STOP
                    || response.aiMessage().hasToolExecutionRequests()) {
                throw new IllegalStateException("Memory generation did not return a complete JSON response");
            }
            try {
                String text = StringUtils.trimToEmpty(response.aiMessage().text());
                if (text.startsWith("```json\n") && text.endsWith("```")) text = text.substring(8, text.length() - 3).trim();
                var object = JSON.readTree(text);
                if (object == null || !object.isObject()) throw new IllegalArgumentException("Return a JSON object, not a quoted string");
                draft = validator.validateAndNormalize(JSON.treeToValue(object, ConversationWorkingMemoryDraft.class));
                if (!draft.getVerifiedFindings().isEmpty()) {
                    if (draft.getVerifiedFindings().stream().anyMatch(f -> f.getSourceMessageId() == null
                            || f.getSourceMessageId() > context.processedUpTo())) {
                        throw BusinessException.badRequest("Fact references evidence outside the processed batch boundary");
                    }
                    List<StoredChatMessage> evidence = context.newMessages();
                    var ids = evidence.stream().map(StoredChatMessage::getId).collect(java.util.stream.Collectors.toSet());
                    if (draft.getVerifiedFindings().stream().anyMatch(f -> !ids.contains(f.getSourceMessageId()))) {
                        evidence = memoryService.loadEvidenceMessages(draft.getVerifiedFindings().stream()
                                .map(ConversationWorkingMemoryDraft.VerifiedFinding::getSourceMessageId).toList());
                    }
                    new edu.zsc.ai.domain.service.ai.workingmemory.WorkingMemoryEvidenceValidator().validate(draft, evidence);
                }
                break;
            } catch (JsonProcessingException | IllegalArgumentException | BusinessException error) {
                if (attempt == MAX_GENERATION_ATTEMPTS) throw new IllegalStateException("Memory JSON validation failed after one repair", error);
                repair = "\n\n上次输出校验失败：" + StringUtils.abbreviate(error.getMessage(), 500)
                        + "\n请根据原始证据重新输出完整 JSON 对象，严格遵守字段类型和枚举，禁止双重编码。";
            }
        }

        long saveStarted = System.nanoTime();
        try {
            memoryService.mutateAgentMemory(MemoryMutationRequest.builder()
                    .operation("CREATE").scope("CONVERSATION").memoryType("WORKFLOW_CONSTRAINT")
                    .subType("CONVERSATION_WORKING_MEMORY").title("当前会话工作记忆")
                    .content(JSON.writeValueAsString(draft)).reason("更新已处理会话证据的任务状态")
                    .expectedProcessedMessageId(context.batchCommit() == null ? context.processedUpTo()
                            : context.batchCommit().observedTailMessageId())
                    .batchCommit(context.batchCommit())
                    .expectedWorkingMemoryUpdatedAt(context.workingMemorySnapshotVersion() == null
                            ? null : context.workingMemorySnapshotVersion().toString())
                    .expectedWorkingMemoryAbsent(context.workingMemorySnapshotVersion() == null).build());
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Failed to serialize validated memory", error);
        }
        log.info("[MemAutoWrite] persistence conversationId={} elapsedMs={}",
                conversationId, (System.nanoTime() - saveStarted) / 1_000_000);
    }

    private String buildInstruction(MemoryWriteContext context) {
        StringBuilder builder = new StringBuilder();
        builder.append("更新当前会话的后台记忆状态。\n");
        builder.append("生成 CONVERSATION_WORKING_MEMORY 的完整 JSON 草稿，由程序校验和保存；无需调用工具。\n\n");
        builder.append("处理边界 processedUpTo=").append(context.processedUpTo())
                .append("，工作记忆快照版本=").append(context.workingMemorySnapshotVersion()).append("。\n");
        builder.append("必填顶层 JSON 字段：currentTask、activeScope、resolvedMilestones、highPriorityCandidates、userConfirmedFacts、verifiedFindings、decisionPriorities、openQuestions。\n");
        builder.append("未确认的检索信息只能放入 highPriorityCandidates。\n");
        builder.append("用户确认的信息只能放入 userConfirmedFacts。\n");
        builder.append("已验证结果只能放入 verifiedFindings。\n");
        builder.append("AI 文本只是模型自述，不能单独作为 verifiedFindings 的已验证工具事实；必须引用成功的工具结果，ERROR 不得改写为成功。\n");
        builder.append("verifiedFindings.exactValue 必须精确，不得使用 ~、约、大约、可能、左右。\n");
        builder.append("resolvedMilestones 只保存已经解决且仍会影响下一轮的事项。\n\n");
        builder.append("新的结构化会话证据（保留来源与长消息末尾纠正）：\n");
        builder.append(buildEvidence(context.newMessages()));
        builder.append("\n仅输出本会话的 JSON 工作记忆，不创建跨会话用户偏好。");
        return builder.toString();
    }

    private String buildEvidence(List<StoredChatMessage> messages) {
        List<ProjectedMessage> projected = messages.stream()
                .map(this::projectMessage)
                .filter(item -> StringUtils.isNotBlank(item.body()))
                .toList();
        int headerChars = projected.stream().mapToInt(item -> item.header().length() + 2).sum();
        int bodyBudget = MAX_TOTAL_EVIDENCE_CHARS - headerChars;
        if (bodyBudget < projected.size() * 64) {
            throw new IllegalStateException("One closed turn exceeds evidence budget; cursor retained");
        }
        List<String> selected = new ArrayList<>();
        for (int i = 0; i < projected.size(); i++) {
            ProjectedMessage item = projected.get(i);
            int allowance = Math.min(MAX_MESSAGE_CHARS, bodyBudget / (projected.size() - i));
            String body = projectBody(item.body(), allowance);
            selected.add(item.header() + "\n" + body);
            bodyBudget -= body.length();
        }
        return String.join("\n\n", selected);
    }

    private ProjectedMessage projectMessage(StoredChatMessage message) {
        String header = "[MESSAGE source_message_id=" + message.getId() + " role=" + message.getRole() + " recorded_at=" + message.getCreatedAt() + "]";
        try {
            ChatMessage deserialized = StoredChatMessageCodec.deserialize(message.getData());
            if (deserialized instanceof UserMessage userMessage) {
                return new ProjectedMessage(header, userMessage.singleText());
            }
            if (deserialized instanceof AiMessage aiMessage) {
                StringBuilder body = new StringBuilder();
                if (StringUtils.isNotBlank(aiMessage.text())) {
                    body.append("AI 自述：").append(aiMessage.text());
                }
                for (ToolExecutionRequest request : aiMessage.toolExecutionRequests()) {
                    if (!body.isEmpty()) {
                        body.append('\n');
                    }
                    body.append("AI 工具调用：tool_call_id=").append(request.id())
                            .append(" tool=").append(request.name())
                            .append(" arguments=").append(request.arguments());
                }
                return new ProjectedMessage(header, body.toString());
            }
            if (deserialized instanceof ToolExecutionResultMessage toolResult) {
                String resultHeader = "[MESSAGE source_message_id=" + message.getId()
                        + " role=TOOL_EXECUTION_RESULT recorded_at=" + message.getCreatedAt() + " tool_result_id=" + toolResult.id()
                        + " tool=" + toolResult.toolName()
                        + " status=" + (Boolean.TRUE.equals(toolResult.isError()) ? "ERROR" : "SUCCESS") + "]";
                return new ProjectedMessage(resultHeader, toolResult.text());
            }
            return new ProjectedMessage(header, message.getData());
        } catch (Exception e) {
            return new ProjectedMessage(header, message.getData());
        }
    }

    private String projectBody(String text, int budget) {
        if (text.length() <= budget) {
            return text;
        }
        String marker = "\n...[中间内容已省略]...\n";
        if (budget <= marker.length() + 2) {
            return text.substring(text.length() - budget);
        }
        int headLength = (budget - marker.length()) / 2;
        int tailLength = budget - marker.length() - headLength;
        return text.substring(0, headLength) + marker + text.substring(text.length() - tailLength);
    }

    private record ProjectedMessage(String header, String body) {
    }

}
