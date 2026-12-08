package edu.zsc.ai.agent.memory;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Keeps the runtime agent policy separate from persistent conversation summaries. */
public final class ConversationChatMemory implements ChatMemory {
    private final Object id;
    private final ChatMemoryStore store;
    private SystemMessage runtimeSystemMessage;

    public ConversationChatMemory(Object id, ChatMemoryStore store) {
        this.id = Objects.requireNonNull(id, "id");
        this.store = Objects.requireNonNull(store, "store");
    }

    @Override public Object id() { return id; }

    @Override public synchronized void add(ChatMessage message) {
        Objects.requireNonNull(message, "message");
        if (message instanceof SystemMessage system && !ChatMemoryCompressor.isCompactionContextMessage(message)) {
            runtimeSystemMessage = system;
            return;
        }
        List<ChatMessage> messages = messages();
        messages.add(message);
        store.updateMessages(id, messages);
    }

    @Override public synchronized void set(Iterable<ChatMessage> messages) {
        Objects.requireNonNull(messages, "messages");
        List<ChatMessage> replacement = new ArrayList<>();
        SystemMessage nextSystem = runtimeSystemMessage;
        for (ChatMessage message : messages) {
            if (message instanceof SystemMessage system && !ChatMemoryCompressor.isCompactionContextMessage(message)) {
                nextSystem = system;
            } else {
                replacement.add(message);
            }
        }
        if (replacement.isEmpty()) throw new IllegalArgumentException("Conversation history must not be empty");
        List<ChatMessage> persisted = new ArrayList<>(replacement.size() + 1);
        if (nextSystem != null) persisted.add(nextSystem);
        persisted.addAll(replacement);
        store.updateMessages(id, persisted);
        runtimeSystemMessage = nextSystem;
    }

    @Override public synchronized List<ChatMessage> messages() {
        List<ChatMessage> messages = new ArrayList<>();
        if (runtimeSystemMessage != null) messages.add(runtimeSystemMessage);
        messages.addAll(store.getMessages(id));
        return messages;
    }

    @Override public synchronized void clear() {
        store.deleteMessages(id);
        runtimeSystemMessage = null;
    }
}
