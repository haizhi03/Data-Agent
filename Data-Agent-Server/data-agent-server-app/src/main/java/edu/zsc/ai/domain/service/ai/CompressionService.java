package edu.zsc.ai.domain.service.ai;

import dev.langchain4j.data.message.ChatMessage;
import edu.zsc.ai.domain.service.ai.model.CompressionResult;

import java.util.List;

public interface CompressionService {

    default CompressionResult compress(List<ChatMessage> messages) {
        return compress(messages, null);
    }

    CompressionResult compress(List<ChatMessage> messages, String previousSummary);
}
