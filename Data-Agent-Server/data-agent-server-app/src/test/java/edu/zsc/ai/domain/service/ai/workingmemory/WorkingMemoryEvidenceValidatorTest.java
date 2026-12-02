package edu.zsc.ai.domain.service.ai.workingmemory;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import edu.zsc.ai.domain.exception.BusinessException;
import edu.zsc.ai.domain.model.entity.ai.*;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkingMemoryEvidenceValidatorTest {
    private final WorkingMemoryEvidenceValidator validator = new WorkingMemoryEvidenceValidator();
    private final LocalDateTime time = LocalDateTime.of(2026, 11, 14, 9, 0);

    @Test void rejectsTransposedDigitsEvenWhenShapeIsValid() {
        assertThrows(BusinessException.class, () -> validator.validate(draft("12,084"), evidence("{\"success\":true,\"rows\":[[12804]]}")));
    }
    @Test void acceptsExactScalarAndDerivesScopeAndTimeFromSource() {
        var draft = draft("12,804");
        var fact = draft.getVerifiedFindings().get(0);
        fact.setConnectionId(999L); fact.setObservedAt("2099-01-01");
        validator.validate(draft, evidence("{\"success\":true,\"rows\":[[12804]]}"));
        assertEquals(7L, fact.getConnectionId());
        assertEquals("app_core", fact.getDatabase());
        assertTrue(fact.getScopeRef().contains("connectionId=7"));
        assertEquals("public", fact.getSchema());
        assertEquals(time.toString(), fact.getObservedAt());
        assertTrue(fact.getRequiresRevalidation());
        assertTrue(fact.getSourceQuery().contains("count(*)"));
    }
    @Test void failedNestedResultCannotSupplyVerifiedValue() {
        assertThrows(BusinessException.class, () -> validator.validate(draft("12804"), evidence(
                "{\"success\":true,\"results\":[{\"success\":false,\"rows\":[[12804]]},{\"success\":true,\"rows\":[[5]]}]}")));
    }
    @Test void errorMessageAndFieldNameAreNotValueEvidence() {
        assertThrows(BusinessException.class, () -> validator.validate(draft("12804"), evidence(
                "{\"success\":true,\"error\":\"12804\",\"12804\":0}")));
    }
    @Test void rejectsMismatchedToolResultId() {
        var draft = draft("12804"); draft.getVerifiedFindings().get(0).setToolResultId("another-call");
        assertThrows(BusinessException.class, () -> validator.validate(draft, evidence("{\"success\":true,\"rows\":[[12804]]}")));
    }
    @Test void aiClaimCannotBeVerifiedEvidence() {
        var draft = draft("12804"); draft.getVerifiedFindings().get(0).setSourceMessageId(4L);
        assertThrows(BusinessException.class, () -> validator.validate(draft, evidence("{\"success\":true,\"rows\":[[5]]}")));
    }
    @Test void userReferenceMustMatchAnEntireValue() {
        var draft = draft("128"); var fact = draft.getVerifiedFindings().get(0);
        fact.setSourceMessageId(1L); fact.setVerifiedFrom("EXPLICIT_CONTEXT");
        assertThrows(BusinessException.class, () -> validator.validate(draft, evidence("{}")));
        fact.setExactValue("12804"); validator.validate(draft, evidence("{}"));
        assertNull(fact.getToolResultId());
    }
    private ConversationWorkingMemoryDraft draft(String exact) {
        return ConversationWorkingMemoryDraft.builder().verifiedFindings(List.of(
                ConversationWorkingMemoryDraft.VerifiedFinding.builder().priority("P0").finding("玩家数")
                        .exactValue(exact).scopeRef("app_core.player").verifiedFrom("SQL_RESULT")
                        .sourceMessageId(3L).toolResultId("sql-1").build())).build();
    }
    private List<StoredChatMessage> evidence(String result) {
        var call = ToolExecutionRequest.builder().id("sql-1").name("executeSelectSql")
                .arguments("{\"connectionId\":7,\"databaseName\":\"app_core\",\"schemaName\":\"public\",\"sqls\":[\"select count(*) from player\"]}").build();
        return List.of(record(1, UserMessage.from("用户确认值 12804 。")), record(2, AiMessage.from(call)),
                record(3, ToolExecutionResultMessage.from("sql-1", "executeSelectSql", result)),
                record(4, AiMessage.from("玩家数是 12804")));
    }
    private StoredChatMessage record(long id, ChatMessage message) {
        return StoredChatMessage.builder().id(id).conversationId(1L).role(message.type().name())
                .data(StoredChatMessageCodec.serialize(message)).createdAt(time).build();
    }
}
