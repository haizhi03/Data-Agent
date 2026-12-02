package edu.zsc.ai.agent.memory.context;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageSerializer;
import java.util.List;

public class ConservativeTokenEstimator {

    private static final int MESSAGE_OVERHEAD = 6;
    private static final int TOOL_OVERHEAD = 12;

    public TokenEstimate estimate(String text) {
        return TokenEstimate.conservative(estimateText(text));
    }

    public int estimateText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        long asciiWords = 0;
        long asciiSpace = 0;
        long punctuation = 0;
        long wide = 0;
        long other = 0;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (codePoint < 128) {
                if (Character.isLetterOrDigit(codePoint)) {
                    asciiWords++;
                } else if (Character.isWhitespace(codePoint)) {
                    asciiSpace++;
                } else {
                    punctuation++;
                }
            } else if (isWide(codePoint)) {
                wide++;
            } else {
                other++;
            }
        }
        long tokens = divideUp(asciiWords, 3)
                + divideUp(asciiSpace, 6)
                + punctuation
                + wide
                + divideUp(other, 2);
        return saturated(tokens);
    }

    public int estimateMessage(ChatMessage message) {
        if (message == null) {
            return 0;
        }
        return saturated((long) MESSAGE_OVERHEAD + estimateText(ChatMessageSerializer.messageToJson(message)));
    }

    public int estimateMessages(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        long total = 2;
        for (ChatMessage message : messages) {
            total += estimateMessage(message);
            if (total >= Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
        }
        return saturated(total);
    }

    public int estimateToolSpecifications(List<ToolSpecification> specifications) {
        if (specifications == null || specifications.isEmpty()) {
            return 0;
        }
        long total = 4;
        for (ToolSpecification specification : specifications) {
            total += TOOL_OVERHEAD + estimateText(String.valueOf(specification));
            if (total >= Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
        }
        return saturated(total);
    }

    private static long divideUp(long value, long divisor) {
        return value == 0 ? 0 : (value + divisor - 1) / divisor;
    }

    private static int saturated(long value) {
        return (int) Math.min(Integer.MAX_VALUE, value);
    }

    private static boolean isWide(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL
                || (codePoint >= 0x1F300 && codePoint <= 0x1FAFF);
    }
}
