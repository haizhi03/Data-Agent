# 后台记忆阻塞聊天的性能修复

## 已定位的慢点

会话 5 的“看看有关 player 的表”在保存用户消息阶段等待数据库 advisory lock，尚未开始主模型请求或表检索。
现场观测到前台锁等待 137 秒，后台事务已持续 169 秒。后台工作线程在持有同一会话事务锁时等待模型响应，
且 JSON 校验失败会触发工具循环，再叠加协调器三次整链重试。早期工具写入失败还会令外层事务变为 rollback-only，
使后续成功结果最终回滚。

## 调整后的执行路径

1. 后台协调器取得独立任务锁：`pg_try_advisory_lock(-conversationId)`，阻止同会话重复后台任务。
2. 在事务外读取证据和已有工作记忆，按来源 ID、工具状态和总长度预算组织输入。
3. 使用 `MEMORY_WRITER` 配置的模型直接生成 JSON，不暴露工具。旧模型配置模式仍可运行。
4. 本地解析、校验和规范化。仅格式或内容校验失败允许一次完整草稿修复；网络错误、截断和保存冲突不会重新执行整条链路。
5. 进入短保存事务，取得前台也使用的正数会话事务锁；复核最新活动消息 ID 和工作记忆快照版本，拒绝过期结果。
6. 保存工作记忆，不调用远程 embedding 模型。该类记忆本来就按会话直接读取，旧向量记录会被清理。
7. 成功后按已有源边界检查推进游标。失败保留游标，后续符合节流条件的聊天完成事件可以重新触发处理。
8. 成功或异常均显式释放后台任务锁；解锁遇到 JDBC 错误时终止连接，避免带锁连接返回连接池。

模型生成和保存分别记录 `generation ... attempt ... elapsedMs` 与 `persistence ... elapsedMs`，协调器保留总耗时和失败日志。
没有引入 LangGraph、新依赖或数据库结构迁移，也没有清空用户会话。

## 验证

- 与修改相关的 15 个测试类共 **118 tests，0 failures，0 errors，0 skipped**。
- 包含 4 项真实 PostgreSQL 集成测试，均使用临时独立 schema，结束后删除，不修改公共 schema 的用户数据。
- 暂停后台任务并保持任务锁时，同会话前台消息保存测得 **7 ms**，且保存完成时后台任务仍未结束。
- 同会话重复后台任务被拒绝；正常结束和抛异常后均能再次取得任务锁。
- 实际数据库验证非法草稿修复后能提交；新消息到达后拒绝旧草稿，原记忆版本保持不变；随后有效草稿仍可正常提交，不受先前失败事务影响。
- 覆盖一次生成成功、一次修复、两次均无效、网络失败、输出截断、保存冲突、模型用途选择、证据投影和连续失败不推进游标。
- 全量检查运行 716 tests，32 failures / 0 errors / 3 skipped。32 项均为已有的英文文案断言与当前中文文案不一致，先前报告也已记录同样 32 项失败；不能描述为全量通过。

```bash
cd Data-Agent-Server
mvn -pl data-agent-server-app -am test \
  -Dtest=ConversationMemoryWriterImplTest,ConversationMemoryAutoWriteCoordinatorTest,MemoryServiceImplTest,AiMessageServicePostgresIntegrationTest,AiMessageServiceImplTest,CustomChatMemoryStoreTest,ChatMemoryCompressorTest,ChatContextUsageIntegrationTest,AgentManagerContextPreparationTest,AgentManagerToolLoopPreparationTest,ConversationMemoryRequestIntegrationTest,ChatEventListenerTest,CompressionServiceImplTest,MemoryContextServiceImplTest,UpdateMemoryToolTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dmemory.db.test=true
```

## 生效与边界

代码与回归已完成，未重启正在运行的后端；需要重新加载后端代码才会生效。
7 ms 是本机数据库并发回归的保存耗时，不是真实模型请求的端到端耗时；未调用真实模型 API，也未实测新版本在线首字延迟。
优化移除了这次已确认的前台锁等待来源，模型推理、网络与 SQL 工具自身的耗时仍取决于各自执行情况。

后台任务锁仍需为每个运行中的任务占用一个连接，数量受现有记忆任务线程池约束；规模扩大时需要同时评估连接池容量。
模型客户端自身的网络超时与底层传输重试仍遵循现有配置；此处限制的是记忆生成流程的一次格式修复，不修改供应商客户端策略。
