package edu.zsc.ai.domain.service.ai.autowrite;

import edu.zsc.ai.domain.service.ai.model.MemoryWriteContext;

/**
 * Generates a bounded JSON draft, validates it locally, then conditionally saves it.
 */
public interface ConversationMemoryWriter {

    void writeMemory(MemoryWriteContext context, Long conversationId, Long userId);
}
