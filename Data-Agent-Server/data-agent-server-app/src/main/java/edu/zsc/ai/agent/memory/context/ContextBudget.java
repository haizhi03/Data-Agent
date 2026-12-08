package edu.zsc.ai.agent.memory.context;

import edu.zsc.ai.config.ai.model.ModelIntegrationException;
import edu.zsc.ai.config.ai.model.ResolvedModelConfig;
import org.springframework.http.HttpStatus;

public record ContextBudget(
        int maxContextTokens,
        int outputReserveTokens,
        int safetyMarginTokens,
        int dynamicContextTokens
) {

    public ContextBudget {
        if (maxContextTokens <= 0 || outputReserveTokens < 0 || safetyMarginTokens < 0 || dynamicContextTokens < 0) {
            throw new IllegalArgumentException("Invalid context budget");
        }
        if ((long) outputReserveTokens + safetyMarginTokens + dynamicContextTokens >= maxContextTokens) {
            throw contextWindowExceeded();
        }
    }

    public static ContextBudget of(int maxContextTokens, int outputReserveTokens,
                                   int safetyMarginTokens, int dynamicContextTokens) {
        return new ContextBudget(maxContextTokens, outputReserveTokens, safetyMarginTokens, dynamicContextTokens);
    }

    public static ContextBudget forModel(ResolvedModelConfig model) {
        Integer configuredOutput = model.options() == null ? null : model.options().maxOutputTokens();
        int output = configuredOutput != null && configuredOutput > 0
                ? configuredOutput : Math.max(1_024, model.maxContextTokens() / 16);
        return new ContextBudget(model.maxContextTokens(), output,
                Math.max(128, model.maxContextTokens() / 100), 0);
    }

    public static ContextBudget forLegacyModel(int maxContextTokens) {
        return new ContextBudget(maxContextTokens, Math.max(1_024, maxContextTokens / 16),
                Math.max(128, maxContextTokens / 100), 0);
    }

    public int remainingHistoryTokens(int fixedRequestTokens) {
        long remaining = (long) maxContextTokens - outputReserveTokens - safetyMarginTokens
                - dynamicContextTokens - fixedRequestTokens;
        return remaining > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(Integer.MIN_VALUE, remaining);
    }

    public int projectionTokensPerToolResult() {
        return Math.max(128, Math.min(1_024, maxContextTokens / 32));
    }

    public static ModelIntegrationException contextWindowExceeded() {
        return new ModelIntegrationException("CONTEXT_WINDOW_EXCEEDED", HttpStatus.PAYLOAD_TOO_LARGE);
    }
}
