# 压缩后重新进入会话的视图冲突修复

## 原因

会话 5 已有一条活动压缩摘要，角色为 SYSTEM。LangChain4j 1.12.2 的
`MessageWindowChatMemory` 仅保留一条 SystemMessage。AiServices 在下一轮重新加入
主 Agent 系统提示词时，会移除已有摘要；持久化层拒绝该不完整视图，抛出
`Active message view conflict for conversation 5`。

原有集成测试覆盖了当轮自动压缩及回复追加，没有覆盖压缩后新建 Agent 再继续下一轮。

## 修复

- 主聊天记忆改为 `ConversationChatMemory`，运行时系统提示词单独保存在该记忆实例中。
- 模型请求合并运行时系统提示词和持久化会话历史；原有 SYSTEM 摘要仍可读取。
- 沿用现有消息持久化、压缩转换与真实冲突检查，不采用删除重建或吞掉异常的处理。
- 不更改会话 5 数据，不需要清空聊天或迁移已有摘要。

## 验证

新增回归在修复前复现 `Active message view conflict`，修复后通过。
真实 PostgreSQL 测试使用独立临时 schema，验证自动压缩后重新创建 Agent、再次调用模型、
保存回复和重载历史，并确认原记录 ID 保留、运行时系统提示词不入库。

```bash
cd Data-Agent-Server
mvn -pl data-agent-server-app -am test \
  -Dtest=AiMessageServiceImplTest,AiMessageServicePostgresIntegrationTest,CustomChatMemoryStoreTest,ChatMemoryCompressorTest,ChatContextUsageIntegrationTest,AgentManagerContextPreparationTest,AgentManagerToolLoopPreparationTest,ConversationMemoryRequestIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dmemory.db.test=true
```

结果：36 tests，0 failures，0 errors，0 skipped。未调用真实模型 API。

本次编译了后端代码，未重启正在运行的后端进程；运行实例需要重新加载代码才能生效。
后台记忆任务持有长事务导致的锁等待是另一项已定位问题，本修复未调整它。
