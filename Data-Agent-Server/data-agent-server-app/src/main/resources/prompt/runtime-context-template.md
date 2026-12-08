<系统上下文 purpose="运行时环境" apply_to="时间解释" strength="参考">
{{SYSTEM_CONTEXT}}
</系统上下文>

<当前会话记忆 purpose="派生任务背景；当前用户纠正优先" apply_to="范围追踪,任务延续" strength="参考">
{{CURRENT_CONVERSATION_MEMORY}}
</当前会话记忆>

<范围提示 purpose="查询范围提示" apply_to="工具选择,对象检索,SQL范围" strength="强">
{{SCOPE_HINTS}}
</范围提示>

<回答偏好 purpose="最终回答偏好" apply_to="语言,格式,可视化" strength="默认">
{{RESPONSE_PREFERENCES}}
</回答偏好>

<持久事实 purpose="经范围过滤的历史参考；当前有效性需核验" apply_to="推理,SQL生成" strength="参考">
{{DURABLE_FACTS}}
</持久事实>

<显式引用 purpose="用户显式引用对象" apply_to="范围确定,对象优先级" strength="最高">
{{EXPLICIT_REFERENCES}}
</显式引用>

<圈选附件 purpose="圈选的表和关系" apply_to="SQL范围,对象身份" strength="最高">
{{ER_QUERY_FOCUS}}
</圈选附件>
