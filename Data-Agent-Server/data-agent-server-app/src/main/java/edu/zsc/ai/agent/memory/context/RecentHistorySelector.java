package edu.zsc.ai.agent.memory.context;

import dev.langchain4j.data.message.ChatMessage;
import edu.zsc.ai.config.ai.model.ProtocolHistory;
import java.util.List;

public class RecentHistorySelector {

    private final ConservativeTokenEstimator tokenEstimator;

    public RecentHistorySelector(ConservativeTokenEstimator tokenEstimator) {
        this.tokenEstimator = tokenEstimator;
    }

    public Selection select(List<ChatMessage> messages, int suffixBudgetTokens) {
        return select(messages, suffixBudgetTokens, false);
    }

    public Selection select(List<ChatMessage> messages, int suffixBudgetTokens, boolean leadingSummary) {
        int minimumSplit = leadingSummary ? 2 : 1;
        if (messages == null || messages.size() <= minimumSplit || suffixBudgetTokens < 0) {
            return Selection.none(messages);
        }
        long suffixTokens = 2;
        for (int index = messages.size() - 1; index >= minimumSplit; index--) {
            suffixTokens += tokenEstimator.estimateMessage(messages.get(index));
            if (suffixTokens > suffixBudgetTokens) {
                return Selection.none(messages);
            }
            if (ProtocolHistory.safeSplit(messages, index) == index) {
                return new Selection(index, List.copyOf(messages.subList(0, index)),
                        List.copyOf(messages.subList(index, messages.size())));
            }
        }
        return Selection.none(messages);
    }

    public record Selection(int splitIndex, List<ChatMessage> prefix, List<ChatMessage> suffix) {
        static Selection none(List<ChatMessage> messages) {
            List<ChatMessage> safeMessages = messages == null ? List.of() : List.copyOf(messages);
            return new Selection(0, List.of(), safeMessages);
        }
    }
}
