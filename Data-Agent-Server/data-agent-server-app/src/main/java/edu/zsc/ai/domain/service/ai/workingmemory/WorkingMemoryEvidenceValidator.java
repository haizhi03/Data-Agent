package edu.zsc.ai.domain.service.ai.workingmemory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Checks provenance and exact leaf values. This does not assert that historical facts remain current. */
public final class WorkingMemoryEvidenceValidator {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?");

    public void validate(ConversationWorkingMemoryDraft draft, List<StoredChatMessage> evidence) {
        Map<Long, StoredChatMessage> records = new HashMap<>();
        Map<Long, ToolExecutionRequest> calls = new HashMap<>();
        Map<String, ToolExecutionRequest> pending = new HashMap<>();
        for (var record : evidence) {
            records.put(record.getId(), record);
            var message = StoredChatMessageCodec.deserialize(record.getData());
            if (message instanceof AiMessage ai) {
                pending.clear();
                if (ai.hasToolExecutionRequests()) for (var call : ai.toolExecutionRequests()) pending.put(call.id(), call);
            } else if (message instanceof ToolExecutionResultMessage tool) {
                var call = pending.remove(tool.id());
                if (call != null && Objects.equals(call.name(), tool.toolName())) calls.put(record.getId(), call);
            } else if (message instanceof UserMessage) pending.clear();
        }
        for (var finding : draft.getVerifiedFindings()) {
            var source = records.get(finding.getSourceMessageId());
            require(source != null, "verifiedFindings.sourceMessageId must reference original evidence");
            var message = StoredChatMessageCodec.deserialize(source.getData());
            if ("EXPLICIT_CONTEXT".equals(finding.getVerifiedFrom())) {
                require(message instanceof UserMessage, "EXPLICIT_CONTEXT must cite a USER message");
                require(containsText(((UserMessage) message).singleText(), finding.getExactValue()), "Exact value not found in user evidence");
                finding.setToolResultId(null);
                finding.setConnectionId(null);
                finding.setDatabase(null);
                finding.setSchema(null);
                finding.setSourceQuery(null);
            } else {
                require(message instanceof ToolExecutionResultMessage, "Verified tool fact must cite a tool result");
                var tool = (ToolExecutionResultMessage) message;
                var call = calls.get(source.getId());
                require(!Boolean.TRUE.equals(tool.isError()) && call != null && Objects.equals(tool.id(), finding.getToolResultId()),
                        "Tool result is failed, unpaired or has mismatched ID");
                if ("SQL_RESULT".equals(finding.getVerifiedFrom())) {
                    require("executeSelectSql".equals(call.name()), "SQL_RESULT requires a successful read-only SQL tool");
                }
                try {
                    JsonNode result = JSON.readTree(tool.text());
                    require(result != null && containsSuccessfulValue(result, finding.getExactValue()),
                            "Exact value not found in a successful tool result");
                    JsonNode args = JSON.readTree(call.arguments());
                    if ("SQL_RESULT".equals(finding.getVerifiedFrom())) {
                        require(args.path("connectionId").isIntegralNumber() && args.path("connectionId").longValue() > 0,
                                "SQL evidence requires an explicit connection ID");
                    }
                    finding.setConnectionId(args.hasNonNull("connectionId") ? args.get("connectionId").longValue() : null);
                    finding.setDatabase(args.path("databaseName").asText(null));
                    finding.setSchema(args.path("schemaName").asText(null));
                    finding.setSourceQuery(args.has("sqls") ? args.get("sqls").toString() : null);
                    finding.setScopeRef("connectionId=" + finding.getConnectionId() + "; database="
                            + finding.getDatabase() + "; schema=" + finding.getSchema());
                } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
                    throw BusinessException.badRequest("Tool evidence must contain structured JSON");
                }
            }
            require(source.getCreatedAt() != null, "Evidence recording time is required");
            finding.setObservedAt(source.getCreatedAt().toString());
            finding.setRequiresRevalidation(true);
        }
    }

    private boolean containsSuccessfulValue(JsonNode node, String exact) {
        if (node.isObject()) {
            if (node.has("success") && !node.path("success").asBoolean()) return false;
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (Set.of("message", "error", "errorMessage", "sql", "query", "arguments", "success", "columns", "headers", "metadata", "elapsedMs").contains(field.getKey())) continue;
                if (containsSuccessfulValue(field.getValue(), exact)) return true;
            }
            return false;
        }
        if (node.isArray()) {
            for (var value : node) if (containsSuccessfulValue(value, exact)) return true;
            return false;
        }
        if (node.isNumber() && NUMBER.matcher(exact).matches()) {
            return node.decimalValue().compareTo(new BigDecimal(exact.replace(",", ""))) == 0;
        }
        if (node.isTextual() && NUMBER.matcher(exact).matches() && NUMBER.matcher(node.asText()).matches()) {
            return new BigDecimal(node.asText().replace(",", "")).compareTo(new BigDecimal(exact.replace(",", ""))) == 0;
        }
        return node.isValueNode() && !node.isNull() && node.asText().equals(exact);
    }

    private boolean containsText(String text, String exact) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_,.])" + Pattern.quote(exact) + "(?![\\p{L}\\p{N}_,.])")
                .matcher(text).find();
    }

    private void require(boolean condition, String message) {
        BusinessException.assertTrue(condition, message);
    }
}
