package edu.zsc.ai.agent.tool.sql.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 归一化后的执行计划节点。无论底层是 MySQL 表格、JSON、TREE 还是 DM 文本，
 * 模型和 UI 都只读这个结构，避免各自解析原始计划。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExplainPlanStep {

    /** 从 0 开始的顺序号，同时作为风险 rowIndex。 */
    private int order;

    /** 树/JSON 计划的父节点 order；未知时为 null。 */
    private Integer parentOrder;

    /** 树深度，根为 0；表格计划为 null。 */
    private Integer depth;

    private String table;

    /** ALL / ref / const / eq_ref / range / index / TABLE SCAN / TEXT 等。 */
    private String accessType;

    private String key;

    /** 实际使用的索引前缀（JSON used_key_parts），没有时为空。 */
    private String usedKeyParts;

    private String possibleKeys;

    private String keyLength;

    private Long estimatedRows;

    /** MySQL filtered 百分比，0-100；未知为 null。 */
    private Double filtered;

    private String extra;

    /** JSON attached_condition、TREE Filter 文本或表格 ref。 */
    private String condition;

    /** 优化器给出的成本（JSON/TREE 中可能包含）。 */
    private String cost;
}
