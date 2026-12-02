package edu.zsc.ai.domain.service.ai.model;

import edu.zsc.ai.config.ai.model.ModelIntegrationException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

public final class CompressionSummary {

    private static final Pattern COMPLETE = Pattern.compile("(?s)^\\s*<summary>\\s*(.*?)\\s*</summary>\\s*$");
    private static final Pattern OPEN = Pattern.compile("(?i)<summary(?:\\s[^>]*)?>");
    private static final Pattern CLOSE = Pattern.compile("(?i)</summary>");
    private static final List<String> REQUIRED_HANDOFF_FIELDS = List.of(
            "## Current handoff", "- 任务：", "- 阶段：", "- 范围：", "- 已验证事实：",
            "- 可复用 SQL：", "- 用户确认：", "- 写操作状态：", "- 阻塞：", "- 下一步："
    );

    private CompressionSummary() {
    }

    public static String requireValidModelOutput(String output) {
        if (output == null || count(OPEN, output) != 1 || count(CLOSE, output) != 1
                || output.toLowerCase().contains("<analysis>")) {
            throw invalid();
        }
        Matcher matcher = COMPLETE.matcher(output);
        if (!matcher.matches()) {
            throw invalid();
        }
        String body = matcher.group(1).trim();
        if (body.isEmpty() || REQUIRED_HANDOFF_FIELDS.stream().anyMatch(field -> !body.contains(field))) {
            throw invalid();
        }
        return output;
    }

    public static ModelIntegrationException invalid() {
        return new ModelIntegrationException("COMPRESSION_OUTPUT_INVALID", HttpStatus.BAD_GATEWAY);
    }

    public static ModelIntegrationException incomplete() {
        return new ModelIntegrationException("COMPRESSION_OUTPUT_INCOMPLETE", HttpStatus.BAD_GATEWAY);
    }

    private static int count(Pattern pattern, String value) {
        int count = 0;
        Matcher matcher = pattern.matcher(value);
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
