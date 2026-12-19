# SQL 解释技能

用于 SQL 解释模式（Explain）。本技能提供“怎么读计划、怎么用证据、风险码含义”，
固定输出结构已由系统提示词定义，这里不再重复。

## 只读边界

- 不执行 INSERT / UPDATE / DELETE / DDL，也不建议直接执行写语句。
- 通过 `explainPlan` 获取普通执行计划，通过元数据工具或只读 SELECT 补充证据。解释模式不支持实际执行统计。
- 不要臆造执行计划；计划与风险以 `explainPlan` 工具返回为准。
- `suggestIndexes` 只返回 DDL 建议，`compareExplainPlans` 只比较计划，二者都不会执行 SQL。

## 计划阅读顺序

1. 先看 `summary`：`fullScanCount`、`maxEstimatedRows`、`filesortCount`、`temporaryTableCount`、`usedIndexes`。
2. 再看 `steps`：按 `order` 描述访问路径；`parentOrder/depth` 表示树形层级。
3. 最后看 `risks`：优先解释 `severity=HIGH` 的项，引用 `evidence`，不要逐行复述原始计划表。
4. `truncated=true` 时只基于已返回部分下结论；`cached=true` 时说明这是缓存计划及生成时间。

## 风险码

- `FULL_TABLE_SCAN`：全表扫描，数据量大时耗时线性增长。
- `NO_INDEX`：过滤/连接列没有可用索引。
- `FILESORT`：需要额外排序，内存不足会落盘。
- `TEMPORARY_TABLE`：使用临时表，常见于 GROUP BY / DISTINCT。
- `JOIN_BUFFER`：连接使用 join buffer，连接列可能缺少索引。
- `RANGE_CHECK`：每个记录重新选择索引范围，通常意味着缺少合适索引。
- `LOW_FILTERED`：扫描后大量行被过滤掉，索引选择性不足。
- `LARGE_ROW_ESTIMATE`：预估扫描行数偏大。

`confidence` 含义：`HIGH` 来自结构化计划字段；`MEDIUM` 来自阈值判断；`LOW` 来自文本计划/推断。
工具未返回风险时写“未发现明显风险”，不要自行补充不存在的风险。

## 索引建议

- 调用 `suggestIndexes`，不要凭 SQL 文本直接给索引。
- 引用建议中的 `columns`、`reason`、`existingIndexes`、`confidence`；如果已有索引覆盖，明确说明无需新增。
- DDL 只能作为建议展示，必须提醒用户：写入成本、存储成本、需在测试环境验证。

## 改写验证

- 改写后用 `compareExplainPlans`，引用 `verdict`（IMPROVED/REGRESSED/UNCHANGED/INCONCLUSIVE）和关键 `changes`。
- 计划改善不等于业务语义等价；无法确认时写“需业务确认”。
