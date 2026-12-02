package edu.zsc.ai.domain.service.agent.runtimecontext.strategy;

import edu.zsc.ai.domain.service.ai.recall.MemoryRecallItem;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MemoryPromptProjectionSupportTest {
    @Test void sqlDetailsAreDeferredUntilRequestedById() {
        var memory = MemoryRecallItem.builder().id(9L).scope("USER").memoryType("GOLDEN_SQL_CASE")
                .subType("VALIDATED_SQL").title("玩家统计案例").content("SELECT secret_detail FROM player;".repeat(300)).build();
        String prompt = MemoryPromptProjectionSupport.renderMemoryList(List.of(memory));
        assertTrue(prompt.contains("memoryId=9"));
        assertTrue(prompt.contains("readMemoryDetail"));
        assertTrue(prompt.contains("玩家统计案例"));
        assertFalse(prompt.contains("secret_detail"));
        assertEquals(prompt, MemoryPromptProjectionSupport.renderScopeHintList(List.of(memory)));
    }
    @Test void longRulesHaveBoundedPreviewsAndAnExplicitDetailReference() {
        var memory = MemoryRecallItem.builder().id(10L).scope("USER").memoryType("BUSINESS_RULE")
                .subType("DOMAIN_RULE").content("业务规则".repeat(1000)).build();
        String prompt = MemoryPromptProjectionSupport.renderMemoryList(List.of(memory));
        assertTrue(prompt.length() < 700);
        assertTrue(prompt.contains("memoryId=10"));
        assertTrue(prompt.contains("readMemoryDetail"));
    }
}
