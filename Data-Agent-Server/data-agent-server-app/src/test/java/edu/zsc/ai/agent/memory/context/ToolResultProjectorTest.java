package edu.zsc.ai.agent.memory.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ToolResultProjectorTest {

    private final ToolResultProjector projector = new ToolResultProjector(new ConservativeTokenEstimator());

    @Test
    void sqlProjectionKeepsColumnsSamplesScaleErrorAndTruncationMarker() throws Exception {
        String exactError = "column amount does not exist";
        String payload = "{\"error\":\"" + exactError + "\",\"columns\":[\"id\",\"amount\",\"currency\",\"note\"],"
                + "\"rowCount\":8,\"rows\":[[1,\"a\",\"CNY\",\"first\"],[2,\"b\",\"CNY\",\"second\"],"
                + "[3,\"c\",\"USD\",\"third\"],[4,\"d\",\"USD\",\"fourth\"]],"
                + "\"execution\":{\"identity\":\"read-user\",\"resultRef\":\"result-7\"},"
                + "\"ignored\":\"" + "x".repeat(4_000) + "\"}";
        ToolExecutionResultMessage original = ToolExecutionResultMessage.builder()
                .id("call-9").toolName("executeSelectSql").text(payload).isError(true).build();

        ToolExecutionResultMessage projected = (ToolExecutionResultMessage) projector.project(List.of(original), 100).get(0);

        assertEquals(original.id(), projected.id());
        assertEquals(original.toolName(), projected.toolName());
        assertTrue(projected.isError());
        JsonNode json = new ObjectMapper().readTree(projected.text());
        assertTrue(json.path("truncated").asBoolean());
        assertEquals(8, json.path("rowCount").asInt());
        assertEquals(exactError, json.path("error").asText());
        assertEquals(3, json.path("rows").size());
        assertEquals(4, json.path("rows").get(0).size());
        assertEquals("first", json.path("rows").get(0).get(3).asText());
        assertEquals("read-user", json.path("execution").path("identity").asText());
        assertEquals("result-7", json.path("execution").path("resultRef").asText());
        assertEquals(4, json.path("columns").size());
    }

    @Test
    void approvalPayloadAndSmallResultsAreNotMechanicallyTruncated() {
        String approval = "{\"status\":\"REQUIRES_CONFIRMATION\",\"confirmation\":{\"sql\":\"DELETE FROM orders "
                + "WHERE id IN (1,2,3)\"},\"note\":\"" + "必须精确保留".repeat(300) + "\"}";
        ToolExecutionResultMessage approvalMessage = ToolExecutionResultMessage.from(
                "write-1", "executeNonSelectSql", approval);
        ToolExecutionResultMessage small = ToolExecutionResultMessage.from("query-1", "executeSelectSql", "{\"rowCount\":1}");

        List<dev.langchain4j.data.message.ChatMessage> result = projector.project(List.of(approvalMessage, small), 20);

        assertSame(approvalMessage, result.get(0));
        assertSame(small, result.get(1));
    }
}
