package edu.zsc.ai.agent.memory.context;

public record TokenEstimate(int tokens, boolean conservative) {

    public TokenEstimate {
        if (tokens < 0) {
            throw new IllegalArgumentException("tokens must not be negative");
        }
    }

    static TokenEstimate conservative(long tokens) {
        return new TokenEstimate((int) Math.min(Integer.MAX_VALUE, Math.max(0, tokens)), true);
    }
}
