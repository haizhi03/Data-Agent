package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;
import edu.zsc.ai.agent.tool.sql.model.ExplainPlanStep;

import java.util.List;

/**
 * 计划格式策略：同一份原始结果由对应格式的 normalizer 转成统一节点。
 * 新增数据库/计划格式时只增加实现，不改 ExplainPlanAnalyzer。
 */
public interface PlanNormalizer {

    ExplainPlanFormat format();

    List<ExplainPlanStep> normalize(List<String> columns, List<List<Object>> rows);
}
