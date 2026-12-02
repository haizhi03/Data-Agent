# Data-Agent 会话记忆改造实施报告

## 1. 实施范围与结论

基线为 `feature/dm-plugin` @ `e31c09e61d4304087c89fe2a968a93bbddd5fd8a`。本次保留 Java / LangChain4j 主链路，未引入 Pi Worker、LangGraph4j、新模型、新队列或新服务。

已完成会话连续性修复、逐请求 Token 预算、增量摘要、工作记忆回注与版本保护、子 Agent 独立输入预算。初始会话连续性改造未修改表结构；后续证据与数据库作用域修复新增 V9 迁移，见 [完整性修复](MEMORY-EVIDENCE-AND-SCOPE-FIX-2026-11-14.md)。

最终架构和状态契约见 `docs/memory-refactor/CONTRACT.md`。

## 2. 核查问题与修复

| 核查项 | 结论 | 修复与位置 |
| --- | --- | --- |
| 工作记忆未进入实际模型请求 | 成立，已修复 | `ChatSessionFactory` 接入 `MemoryContextService` 和 `RuntimeContextManager`；`ConversationMemoryRequestIntegrationTest` 验证最终模型请求包含工作记忆和当前输入。 |
| Token 口径混用 | 成立，已修复 | `ChatMemoryCompressor` 使用完整模型视图估计，压缩调用 usage 单独保留，不再把摘要 outputTokens 当作上下文大小。 |
| 反复压缩只是拼接 | 成立，已修复 | `CompressionService.compress(messages, previousSummary)` 将旧摘要与新增历史一起交给摘要模型，只保留一份最新摘要。 |
| 按消息数切分、短会话漏判 | 成立，已修复 | `RecentHistorySelector` 按 Token 选择安全后缀；少于四条消息也进行工具投影和硬预算检查。 |
| 压缩后追加/重试删建消息 | 成立，已修复 | `AiMessageServiceImpl` 区分追加、重试和压缩提交，不再删除重建活动消息；保留稳定 ID 和提取游标。 |
| 抽取证据不完整 | 成立，已修复 | `ConversationMemoryWriterImpl` 包含来源消息 ID、工具调用/结果 ID、错误和末尾纠正，单条及总证据均有预算。 |
| 存储读写中隐式摘要、长事务 | 成立，已修复 | `CustomChatMemoryStore` 不再调用摘要模型；摘要在数据库事务外生成，消息提交使用短事务和源边界检查。 |
| 子 Agent 输入无界 | 部分成立，已修复 | 已有用途模型和输出配置继续复用；`SubAgentFactory` 为 Explorer、Planner、Memory Writer 接入各自上下文预算和工具投影。 |

集成审查另外发现并修复：

- 自动压缩后框架仍持有旧内存。后续已移除 `ViewTransition` 及两处 `synchronizeMemoryView` 调用，持久化当前模型视图成为唯一权威来源，保存时只追加快照末尾之后的新 AI/工具消息。
- 主系统提示词不再作为聊天历史压缩或入库，只作为固定请求开销。
- 工具结果投影与原始持久化分离，模型可见缩减结果，保留消息仍保存原始内容。
- 手动连续压缩先重建“摘要＋保留消息”的模型视图。
- 工作记忆 CREATE 和 UPDATE 都校验 `updatedAt`；“快照不存在”单独标记，手动与后台写入共用 PostgreSQL 会话级事务锁，覆盖并发创建。
- 当前用户原文标记为“唯一当前任务事实与范围”，工作记忆仅作为派生背景，不使用关键词或物理时间猜测用户纠正。

## 3. 最终架构与副作用边界

- **事实来源**：`ai_stored_chat_message` 的原始用户、AI、工具调用和工具结果记录。审批、执行状态仍以业务记录为准。
- **派生状态**：压缩摘要、工作记忆和检索记忆。它们不覆盖原始事实。
- **逐请求入口**：`AgentManager` / `SubAgentFactory` 使用 LangChain4j 1.12.2 `AiServices.chatRequestTransformer`，覆盖首次请求和工具循环后续请求。
- **模型视图**：固定系统提示＋有效摘要＋近期历史＋瞬态运行时上下文。自动与手动压缩统一经过准备、预算、选择、摘要和提交流程。
- **持久化**：数据库当前模型视图是唯一权威来源。`appendConversationMessages` 在框架历史中定位持久化末尾，只追加新产生的 AI/工具消息；完整重试不重复，找不到锚点则明确冲突。压缩只标记覆盖记录并追加摘要，不删建保留消息。会话消息提交使用 JVM 锁和 PostgreSQL `pg_advisory_xact_lock` 协调多实例写入。
- **摘要元数据**：现有 `data` JSON 的 `__dataAgent.compression` 扩展保存摘要版本、源边界、覆盖首末 ID 和 `firstKeptMessageId`；`StoredChatMessageCodec` 在读取时剥离扩展，旧 JSON 保持兼容。
- **取消与失败**：摘要调用前后及提交前检查取消；空、截断、格式错误、无缩减摘要不覆盖旧状态。硬超限返回 `CONTEXT_WINDOW_EXCEEDED`，不发送已知超限请求。

## 4. 数据兼容、迁移与回退

- 初始连续性改造没有 Schema 变更。后续 V9 为 `ai_memory` 增加连接、数据库、Schema 和结构化工作状态字段；现有消息格式仍兼容。
- 旧消息 JSON 无扩展字段时按原格式读取；新增元数据不进入 LangChain4j 消息对象。
- 回退代码时不需要删除新消息；旧代码不能直接理解带扩展的 JSON，因此回退前应保留当前兼容读取层，或先导出/转换新增摘要记录，不能直接丢弃用户历史。
- 用户主动删除会话仍按原业务规则删除消息。

## 5. 默认预算与阈值

- 主/子 Agent 输出预留：使用模型配置的 `maxOutputTokens`；未配置时按窗口约 1/16，最低 1024。
- 安全余量：主请求为窗口约 1%，最低 128；摘要请求最低 64。
- 单工具结果投影：128～1024 Tokens，随窗口调整；普通文本预览有界，结构化 SQL 保留列、少量样例行、rowCount 和执行状态。
- 摘要输出：最多 4096 Tokens，并受摘要模型窗口及输出配置约束。
- 压缩完成元数据缓存：最多 100 个会话，30 分钟未访问后过期；删除会话立即失效。视图转换缓存已随增量持久化改造移除。
- 工作记忆证据：单条最多 3000 字符，总计最多 24000 字符，按从旧到新完整轮次分批；本批每条消息均保留来源头和有界正文，超大单轮无法容纳时保留游标并报错。
- Token 数值均为明确标记的保守估计，不是供应商精确 tokenizer。

## 6. 验证结果

基线相关 38 个测试通过。最终集中回归命令：

```bash
cd Data-Agent-Server
mvn -pl data-agent-server-app -am test \
  -Dtest=AiMessageServiceImplTest,CustomChatMemoryStoreTest,ChatMemoryCompressorTest,CompressionServiceImplTest,ProtocolHttpContractTest,ProtocolHistoryAndOptionsTest,RequestContextPreparerTest,ToolResultProjectorTest,AgentManagerContextPreparationTest,AgentManagerToolLoopPreparationTest,ConversationMemoryRequestIntegrationTest,ChatSessionRuntimeContextTest,ChatSessionModelSnapshotTest,ConversationMemoryWriterImplTest,ConversationMemoryAutoWriteCoordinatorTest,MemoryServiceImplTest,MemoryContextServiceImplTest,UpdateMemoryToolTest,MemoryUtilTest,SubAgentMemoryTest,RuntimeContextManagerTest,AiMessageServicePostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dmemory.db.test=true
```

结果：**180 tests，0 failures，0 errors，0 skipped，BUILD SUCCESS**。

覆盖：统一自动/手动压缩流程、无 `ViewTransition` 的增量追加、重复新消息歧义拒绝、仅摘要视图追加、压缩后追加/重试、连续五次压缩、短会话大工具结果、工具配对、Token 口径、系统提示边界、原始结果与投影分离、摘要异常/取消、工作记忆 CREATE/UPDATE/空快照过期保护、最终模型请求回注、工具循环重新预算、子 Agent 预算和协议重载。

真实 PostgreSQL 验证使用本机 `data-agent-postgres` 的独立临时 schema，执行后删除：

- 追加→压缩→追加→重试→重载，验证 ID、顺序、状态、摘要版本和边界。
- 两个并发相同视图重试不产生重复记录。
- 真实 `AiServices + ChatMemoryCompressor + CustomChatMemoryStore + PostgreSQL` 下，自动压缩后 AI 响应正常追加，不再发生视图冲突。

全量回归命令：

```bash
mvn -pl data-agent-server-app -am test
```

全量结果详见第 9 节的既有测试缺口；本报告不以集中回归替代或掩盖全量结果。

## 7. 任务集成与独立审查

- Worker A：持久化、稳定 ID、压缩元数据和确定性存储，已完成并集成。
- Worker B：Token 预算、工具投影、近期保留、增量摘要和失败处理，已完成并集成。
- Worker C：工作记忆回注、结构化证据和过期协调，已完成并集成。
- 主控：请求变换器、子 Agent 接线、条件更新、真实数据库和最终模型请求验收，已完成。
- 独立审查：发现框架旧内存、UPDATE 版本绕过、当前纠正优先级等问题后已逐项修复并复核；真实 AiServices/PostgreSQL 测试用于验证关键修复，而非只检查 mock 调用。

## 8. 官方参考

访问日期：2026-11-12。

- [Pi Agent Core](https://github.com/earendil-works/pi/blob/main/packages/agent/README.md)：区分原始 AgentMessage 与 LLM 视图，并在每次请求前准备上下文。Core 本身不自动提供完整压缩或持久化。
- [Pi Compaction](https://github.com/earendil-works/pi/blob/main/packages/coding-agent/docs/compaction.md) 及[实现](https://github.com/earendil-works/pi/blob/main/packages/coding-agent/src/core/compaction/compaction.ts)：参考 Token 保留近期历史、旧摘要增量更新、`firstKeptEntryId` 和原始日志投影。核查到文档相关提交 `6fcb48670fc0e6672a644f3b2691010321734426`。
- [DeepSeek Harness Compaction](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/compaction/compaction/README.md) 与 [Basic](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/compaction/compaction-basic/README.md)：参考确定性重放、安全边界、预算内失败和硬超限语义。
- [DeepSeek Tool Result Pruner](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/compaction/compaction-tool-result-pruner/README.md)：参考原始结果保留与模型可见缩减分离。核查到相关提交 `819eb8078e55558e65353fbf69894911cedc0f05`。

未采用 Pi 的分支树、插件体系、默认预算数字或完整事件平台，也未照搬机械头尾截断。

## 9. 限制与未验证项

- 未调用真实模型 API；摘要语义正确性、供应商 Token 精确值和真实模型切换仍需在线验证。
- 摘要输入超独立预算时明确失败，未实现有界分块摘要；不承诺摘要无损或任务完全恢复。
- 子 Agent 使用独立预算、工具投影和明确超限失败，没有为子 Agent 再运行一套主会话摘要流程。
- 未新增模型溢出自动重试，避免在未知写入结果下重复执行工具。
- 当前用户输入是最高优先级事实，工作记忆是派生背景；系统不尝试用有限自然语言规则推断每次纠正的完整语义，但模型是否始终遵守提示词优先级不能由代码保证。
- 会话工作记忆保存已跳过远程 embedding，仅按会话直接加载；其他类型记忆仍沿用原有 embedding 重建流程。后台抽取使用独立任务锁，模型调用不再占用前台消息保存锁，见 [后台记忆性能修复](BACKGROUND-MEMORY-PERFORMANCE-FIX-2026-11-13.md)。
- 全量回归共 `702 tests`，其中 `32 failures / 0 errors / 5 skipped`；失败均为本任务范围外的英文测试断言与当前中文工具文案不一致，不能描述为全量通过。集中记忆与协议回归及真实 PostgreSQL 验收均已通过。
