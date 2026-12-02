package edu.zsc.ai.config.ai;

import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import edu.zsc.ai.agent.memory.ConversationChatMemory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Shared LangChain4j config (memory, etc.). ReActAgent beans are defined in
 * {@link AgentManager} so that we can select by request model.
 */
@Configuration
@Slf4j
@RequiredArgsConstructor
public class LangChain4jConfig {

    private final ChatMemoryStore chatMemoryStore;

    @Bean
    @ConditionalOnMissingBean
    public ChatMemoryProvider chatMemoryProvider() {
        return memoryId -> new ConversationChatMemory(memoryId, chatMemoryStore);
    }
}
