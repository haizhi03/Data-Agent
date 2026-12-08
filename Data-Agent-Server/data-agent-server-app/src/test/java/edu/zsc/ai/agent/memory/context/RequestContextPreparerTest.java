package edu.zsc.ai.agent.memory.context;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import edu.zsc.ai.config.ai.model.ModelIntegrationException;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RequestContextPreparerTest {

    private final ConservativeTokenEstimator estimator = new ConservativeTokenEstimator();
    private final RequestContextPreparer preparer = new RequestContextPreparer();

    @Test
    void conservativeEstimateWeightsChineseSqlAndJsonAndIncludesMessageOverhead() {
        int ascii = estimator.estimateText("abcdefghijkl");
        int chinese = estimator.estimateText("数据库连接查询订单表结构");
        int json = estimator.estimateText("{\"a\":1,\"b\":2}");
        int punctuationFree = estimator.estimateText("aaaaaaaaaaaaaa");

        assertTrue(chinese > ascii);
        assertTrue(json > estimator.estimateText("aaaaaaaaaaaa"));
        assertTrue(estimator.estimateText("SELECT * FROM orders WHERE id = 123;") > punctuationFree / 2);
        assertTrue(estimator.estimateMessage(UserMessage.from("中文")) > estimator.estimateText("中文"));
        assertTrue(estimator.estimateMessages(List.of(UserMessage.from("a"), UserMessage.from("b")))
                > estimator.estimateMessage(UserMessage.from("a")));
        assertTrue(estimator.estimateToolSpecifications(List.of(ToolSpecification.builder()
                .name("executeSelectSql").description("执行只读 SQL 查询").build())) > 0);
        assertTrue(estimator.estimate("plain").conservative());
    }

    @Test
    void requestBudgetIncludesSystemToolsDynamicContextOutputAndSafetyReserve() {
        ChatRequest request = ChatRequest.builder()
                .messages(SystemMessage.from("系统约束".repeat(30)), UserMessage.from("最新问题"))
                .toolSpecifications(ToolSpecification.builder().name("query").description("查询".repeat(30)).build())
                .build();
        ContextBudget budget = ContextBudget.of(20_000, 2_000, 500, 700);

        RequestPreparationResult result = preparer.prepareDetailed(request, budget);

        int expectedFixed = estimator.estimateMessage(request.messages().get(0))
                + estimator.estimateToolSpecifications(request.toolSpecifications());
        assertEquals(expectedFixed, result.fixedTokens().tokens());
        assertEquals(estimator.estimateMessages(List.of(request.messages().get(1))), result.historyTokens().tokens());
        assertEquals(expectedFixed + result.historyTokens().tokens(), result.inputTokens().tokens());
        assertEquals(20_000 - 2_000 - 500 - 700 - expectedFixed, result.remainingHistoryTokens());
        assertSame(request, result.request());
        assertEquals(request, preparer.prepare(request, budget));
        assertEquals(request, preparer.prepare(request, "memory-1", budget));
    }

    @Test
    void requestPreparerProjectsLargeToolResultWithoutBreakingProtocolIdentity() {
        String rows = "{\"columns\":[\"id\",\"value\"],\"rowCount\":200,\"rows\":["
                + "[1,\"" + "x".repeat(5_000) + "\"],[2,\"two\"]]}";
        ToolExecutionResultMessage tool = ToolExecutionResultMessage.from("call-1", "executeSelectSql", rows);
        ChatRequest request = ChatRequest.builder().messages(
                UserMessage.from("query"),
                AiMessage.from(ToolExecutionRequest.builder().id("call-1").name("executeSelectSql").arguments("{}").build()),
                tool
        ).build();

        ChatRequest prepared = preparer.prepare(request, ContextBudget.of(20_000, 1_000, 100, 0));

        ToolExecutionResultMessage projected = (ToolExecutionResultMessage) prepared.messages().get(2);
        assertEquals("call-1", projected.id());
        assertEquals("executeSelectSql", projected.toolName());
        assertTrue(projected.text().contains("\"truncated\":true"));
        assertTrue(projected.text().contains("\"rowCount\":200"));
        assertTrue(projected.text().length() < rows.length());
    }

    @Test
    void requestPreparerRejectsKnownHardOverflowInsteadOfDroppingLatestUserMessage() {
        ChatRequest request = ChatRequest.builder()
                .messages(UserMessage.from("必须保留的最新用户要求" + "数据".repeat(2_000)))
                .build();

        ModelIntegrationException error = assertThrows(ModelIntegrationException.class,
                () -> preparer.prepare(request, ContextBudget.of(500, 50, 20, 0)));

        assertEquals("CONTEXT_WINDOW_EXCEEDED", error.getReason());
    }

    @Test
    void recentHistorySelectorUsesTokensAndOnlyProtocolSafeBoundaries() {
        List<ChatMessage> messages = List.of(
                UserMessage.from("old" + "x".repeat(2_000)),
                UserMessage.from("tool turn"),
                AiMessage.from(ToolExecutionRequest.builder().id("call-1").name("query").arguments("{}").build()),
                ToolExecutionResultMessage.from("call-1", "query", "ok"),
                UserMessage.from("latest")
        );
        int latestTokens = estimator.estimateMessage(messages.get(4));

        RecentHistorySelector.Selection selection = new RecentHistorySelector(estimator)
                .select(messages, latestTokens + 2);

        assertEquals(4, selection.splitIndex());
        assertEquals(List.of(messages.get(4)), selection.suffix());
        assertEquals(messages.subList(0, 4), selection.prefix());
    }
}
