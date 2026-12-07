package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** explainPlan 工具的结构化结果，供模型直接引用，不再回传原始 SQL。 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AgentExplainPlanResult {

    private boolean success;

    /** 失败原因，仅在 success=false 时有值。 */
    private String message;

    /** 连接对应的数据库类型，例如 mysql / dm。 */
    private String dialect;

    /** 实际解析出的计划格式。 */
    private ExplainPlanFormat format;

    /** 归一化后的计划节点；UI 优先渲染它，模型也直接引用它。 */
    private List<ExplainPlanStep> steps;

    private ExplainPlanSummary summary;

    /** 原始计划表格，保留给 UI 兜底展示；模型不应逐行复述。 */
    private List<String> columns;

    private List<List<Object>> rows;

    private List<ExplainPlanRisk> risks;

    /** 计划行数或字符数超过上限时为 true。 */
    private boolean truncated;

    /** 命中后端缓存时为 true。 */
    private boolean cached;

    /** 是否使用 EXPLAIN ANALYZE（真实执行只读查询）。 */
    private boolean analyze;

    /** 被解释 SQL 的前 120 个字符，便于卡片与会话关联。 */
    private String sqlPreview;

    /** 计划生成时间（ISO-8601）。缓存命中时保留原始生成时间。 */
    private String explainedAt;

    /** 缓存过期时间（ISO-8601）；未缓存时为 null。 */
    private String expiresAt;

    public static AgentExplainPlanResult fail(String message) {
        return AgentExplainPlanResult.builder()
                .success(false)
                .message(message)
                .build();
    }
}
