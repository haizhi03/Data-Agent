package edu.zsc.ai.agent.memory.context;

import dev.langchain4j.model.chat.request.ChatRequest;

public record RequestPreparationResult(
        ChatRequest request,
        TokenEstimate inputTokens,
        TokenEstimate fixedTokens,
        TokenEstimate historyTokens,
        int remainingHistoryTokens,
        boolean toolResultsProjected
) {
}
