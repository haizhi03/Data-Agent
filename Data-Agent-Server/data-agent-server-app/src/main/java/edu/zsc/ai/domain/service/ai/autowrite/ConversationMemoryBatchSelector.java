package edu.zsc.ai.domain.service.ai.autowrite;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessage;
import edu.zsc.ai.domain.model.entity.ai.StoredChatMessageCodec;
import java.util.*;

/** Oldest first. The message limit is soft: a complete tool-heavy turn stays together. */
public final class ConversationMemoryBatchSelector {
    private ConversationMemoryBatchSelector() { }

    public static List<StoredChatMessage> select(List<StoredChatMessage> messages, int softLimit) {
        int lastClosed = 0;
        Set<String> pending = new HashSet<>();
        boolean hasUser = false;
        boolean finalAnswer = false;
        for (int i = 0; i < messages.size(); i++) {
            var stored = messages.get(i);
            if ("USER".equals(stored.getRole())) {
                if (!pending.isEmpty()) return List.copyOf(messages.subList(0, lastClosed));
                if (finalAnswer && lastClosed >= softLimit) break;
                hasUser = true;
                finalAnswer = false;
            }
            // Invalid or orphaned protocol evidence is retained for repair, never skipped.
            try {
                var message = StoredChatMessageCodec.deserialize(stored.getData());
                if (message instanceof AiMessage ai) {
                    if (!pending.isEmpty()) break;
                    if (ai.hasToolExecutionRequests()) {
                        for (var call : ai.toolExecutionRequests()) {
                            if (!pending.add(call.id())) throw new IllegalArgumentException("Duplicate tool call");
                        }
                        finalAnswer = false;
                    } else {
                        finalAnswer = hasUser;
                    }
                } else if (message instanceof ToolExecutionResultMessage tool) {
                    if (!pending.remove(tool.id())) break;
                    finalAnswer = false;
                }
            } catch (RuntimeException error) {
                break;
            }
            boolean nextTurn = i + 1 == messages.size() || "USER".equals(messages.get(i + 1).getRole());
            if (finalAnswer && pending.isEmpty() && nextTurn) {
                lastClosed = i + 1;
                if (lastClosed >= softLimit) break;
            }
        }
        return List.copyOf(messages.subList(0, lastClosed));
    }
}
