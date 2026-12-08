package edu.zsc.ai.agent.memory.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class ToolResultProjector {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_SAMPLE_ROWS = 3;

    private final ConservativeTokenEstimator tokenEstimator;

    public ToolResultProjector(ConservativeTokenEstimator tokenEstimator) {
        this.tokenEstimator = tokenEstimator;
    }

    public List<ChatMessage> project(List<ChatMessage> messages, int maxResultTokens) {
        if (messages == null || messages.isEmpty()) {
            return messages == null ? List.of() : messages;
        }
        List<ChatMessage> projected = new ArrayList<>(messages.size());
        for (ChatMessage message : messages) {
            projected.add(message instanceof ToolExecutionResultMessage tool
                    ? project(tool, maxResultTokens) : message);
        }
        return List.copyOf(projected);
    }

    public ToolExecutionResultMessage project(ToolExecutionResultMessage message, int maxResultTokens) {
        String text = message.text();
        if (text == null || tokenEstimator.estimateText(text) <= Math.max(1, maxResultTokens)
                || requiresExactPayload(message)) {
            return message;
        }

        String projectedText;
        try {
            JsonNode parsed = MAPPER.readTree(text);
            if (!(parsed instanceof ObjectNode object)) {
                return textPreview(message, text);
            }
            ProjectionState state = new ProjectionState(Math.max(128, maxResultTokens * 2));
            JsonNode projected = projectNode(object, null, state);
            if (!(projected instanceof ObjectNode result)) {
                return textPreview(message, text);
            }
            if (!state.truncated) {
                return message;
            }
            result.put("truncated", true);
            result.put("originalChars", text.length());
            result.put("projection", "MODEL_VIEW");
            projectedText = MAPPER.writeValueAsString(result);
        } catch (Exception notJson) {
            return textPreview(message, text);
        }
        if (projectedText.length() >= text.length()
                || tokenEstimator.estimateText(projectedText) >= tokenEstimator.estimateText(text)) {
            return message;
        }
        return ToolExecutionResultMessage.builder()
                .id(message.id())
                .toolName(message.toolName())
                .text(projectedText)
                .isError(message.isError())
                .attributes(message.attributes())
                .build();
    }

    private JsonNode projectNode(JsonNode node, String fieldName, ProjectionState state) {
        if (node == null || node.isNull() || node.isNumber() || node.isBoolean()) {
            return node;
        }
        if (node.isTextual()) {
            String value = node.textValue();
            if (isExactField(fieldName) || value.length() <= state.maxStringChars) {
                return node;
            }
            state.truncated = true;
            int head = state.maxStringChars * 3 / 5;
            int tail = state.maxStringChars - head;
            return MAPPER.getNodeFactory().textNode(value.substring(0, head)
                    + "\n...[TRUNCATED " + (value.length() - head - tail) + " chars]...\n"
                    + value.substring(value.length() - tail));
        }
        if (node.isArray()) {
            ArrayNode array = MAPPER.createArrayNode();
            boolean rows = "rows".equals(fieldName);
            boolean preserveStructure = "columns".equals(fieldName) || "row".equals(fieldName);
            int limit = rows ? MAX_SAMPLE_ROWS : Math.min(node.size(), 8);
            if (!preserveStructure && node.size() > limit) {
                state.truncated = true;
            }
            int size = preserveStructure ? node.size() : Math.min(node.size(), limit);
            for (int i = 0; i < size; i++) {
                array.add(projectNode(node.get(i), rows ? "row" : fieldName, state));
            }
            return array;
        }
        if (node.isObject()) {
            ObjectNode object = MAPPER.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                object.set(field.getKey(), projectNode(field.getValue(), field.getKey(), state));
            }
            return object;
        }
        return node;
    }

    private ToolExecutionResultMessage textPreview(ToolExecutionResultMessage message, String text) {
        if (Boolean.TRUE.equals(message.isError())) {
            return message;
        }
        int maxChars = 1_024;
        if (text.length() <= maxChars) {
            return message;
        }
        ObjectNode result = MAPPER.createObjectNode();
        result.put("truncated", true);
        result.put("originalChars", text.length());
        result.put("projection", "MODEL_VIEW");
        result.put("textPreview", text.substring(0, 640)
                + "\n...[TRUNCATED]...\n" + text.substring(text.length() - 256));
        return ToolExecutionResultMessage.builder()
                .id(message.id()).toolName(message.toolName())
                .text(result.toString()).isError(message.isError()).attributes(message.attributes()).build();
    }

    private static boolean requiresExactPayload(ToolExecutionResultMessage message) {
        String text = message.text();
        return "executeNonSelectSql".equals(message.toolName())
                && (text.contains("REQUIRES_CONFIRMATION") || text.contains("\"confirmation\""));
    }

    private static boolean isExactField(String fieldName) {
        return "error".equals(fieldName) || "sql".equals(fieldName) || "sqlPreview".equals(fieldName)
                || "confirmation".equals(fieldName) || "execution".equals(fieldName);
    }

    private static final class ProjectionState {
        private final int maxStringChars;
        private boolean truncated;

        private ProjectionState(int maxStringChars) {
            this.maxStringChars = maxStringChars;
        }
    }
}
