package edu.zsc.ai.domain.event;

import dev.langchain4j.invocation.InvocationParameters;
import org.springframework.context.ApplicationEvent;

public class ChatCompletedEvent extends ApplicationEvent {

    private final Long conversationId;
    private final Integer outputTokens;
    private final Integer totalTokens;
    private final Integer contextTokens;
    private final InvocationParameters invocationParameters;

    public ChatCompletedEvent(Object source,
                              Long conversationId,
                              Integer outputTokens,
                              Integer totalTokens) {
        this(source, conversationId, outputTokens, totalTokens, null);
    }

    public ChatCompletedEvent(Object source, Long conversationId, Integer outputTokens, Integer totalTokens,
                              InvocationParameters invocationParameters) {
        this(source, conversationId, outputTokens, totalTokens, invocationParameters, null);
    }

    public ChatCompletedEvent(Object source, Long conversationId, Integer outputTokens, Integer totalTokens,
                              InvocationParameters invocationParameters, Integer contextTokens) {
        super(source);
        this.conversationId = conversationId;
        this.outputTokens = outputTokens;
        this.totalTokens = totalTokens;
        this.contextTokens = contextTokens;
        this.invocationParameters = invocationParameters;
    }

    public InvocationParameters getInvocationParameters() { return invocationParameters; }

    public Long getConversationId() {
        return conversationId;
    }

    public Integer getOutputTokens() {
        return outputTokens;
    }

    public Integer getTotalTokens() {
        return totalTokens;
    }

    public Integer getContextTokens() { return contextTokens; }
}
