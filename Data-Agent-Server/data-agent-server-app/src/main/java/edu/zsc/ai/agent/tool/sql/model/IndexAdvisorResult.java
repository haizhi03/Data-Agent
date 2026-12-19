package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 索引建议工具的结构化结果。 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class IndexAdvisorResult {

    private boolean success;

    private String message;

    private String dialect;

    private List<String> tables;

    private List<IndexSuggestion> suggestions;

    /** 元数据缺失、文本计划无法精确识别谓词列等提示。 */
    private List<String> warnings;

    private String analyzedAt;

    public static IndexAdvisorResult fail(String message) {
        return IndexAdvisorResult.builder()
                .success(false)
                .message(message)
                .suggestions(List.of())
                .warnings(List.of())
                .build();
    }
}
