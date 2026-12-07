package edu.zsc.ai.agent.tool.sql.plan;

import edu.zsc.ai.agent.tool.sql.model.ExplainPlanFormat;

import java.util.EnumMap;
import java.util.Map;

/** 格式 → normalizer 的策略注册表。 */
public final class PlanNormalizerResolver {

    private static final Map<ExplainPlanFormat, PlanNormalizer> NORMALIZERS = new EnumMap<>(ExplainPlanFormat.class);

    static {
        register(TabularPlanNormalizer.INSTANCE);
        register(JsonPlanNormalizer.INSTANCE);
        register(TreePlanNormalizer.INSTANCE);
        register(TextPlanNormalizer.INSTANCE);
    }

    private PlanNormalizerResolver() {
    }

    private static void register(PlanNormalizer normalizer) {
        NORMALIZERS.put(normalizer.format(), normalizer);
    }

    public static PlanNormalizer resolve(ExplainPlanFormat format) {
        if (format == null) {
            return TextPlanNormalizer.INSTANCE;
        }
        return NORMALIZERS.getOrDefault(format, TextPlanNormalizer.INSTANCE);
    }
}
