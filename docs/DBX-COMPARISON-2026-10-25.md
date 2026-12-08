# Data-Agent 与 dbx：值得吸收的能力及实施顺序

检查日期：2026-10-25～2026-10-26（北京时间）。Data-Agent 基于当前工作区及上一轮表功能检查；dbx 基于本轮读取的 `main` 快照 [`4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4`](https://github.com/t8y2/dbx/tree/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4)。以下链接固定到该快照，避免上游变化后无法复核。

本轮查看了 dbx 官方文档、结构编辑模型与能力定义、后端 DDL 校验、数据编辑器保存链路、元数据缓存、Schema/数据比较模型、AI 上下文及 MCP 策略。未运行 dbx、未做实库功能认证；文档声明、代码实现和已验证行为分别看待。

**结论：最值得借鉴的是可审查的数据库操作流程，以及数据库能力边界、工作现场上下文和高频表格交互。Data-Agent 应继续聚焦 DM 开发工作台，优先补齐结构管理和写入正确性，再扩展比较、诊断和外部工具接口。**

## 1. 第一批值得实施的能力

这里的 P0 是涉及真实写入的发布门槛；P1 是近期主要产品功能。规模是相对工程范围，不是人日承诺。

| 优先级 | 能力 | Data-Agent 现状 | 建议首批范围 | 收益 / 规模 |
| --- | --- | --- | --- | --- |
| P0 | 数据库能力配置 | 已有插件 SPI，但界面行为仍分散，部分控件没有实际链路 | 能否创建/改列/改主键/建索引/事务 DDL、版本/权限和不支持原因；后端再次判定 | 减少无效入口和错误方言；中 |
| P0 | 表格写入 SQL 预览 | 已有本地暂存和批次提交；缺少统一的表格提交预览 | 展示目标、操作数、匹配条件、SQL/参数、执行模式；预览绑定不可变计划 | 使表格编辑可检查；中 |
| P0 | 连接只读和生产保护 | 已有账号/组织及 Agent 授权；连接模型没有同等生产/只读产品属性 | 明确环境标签/颜色、只读设置、生产写入逐次确认，覆盖 SQL、表格、DDL、导入和 Agent | 减少操作错库；中 |
| P0 | 元数据统一刷新 | 已有树缓存、补全缓存及部分 DDL 事件；入口覆盖不足 | 统一对象身份与失效事件、抑制过期响应、按详情分项加载 | 结构变更后各界面一致；中 |
| P1 | 完整表结构设计器 | 建表不完整，已有表字段/索引/约束增改缺完整专用链路 | 字段及主键/索引/约束草稿、差异、检查、SQL 预览、逐步结果、回读 | 补齐核心数据库开发任务；大 |
| P1 | 单元格详情与明确值语义 | 通用输入、NULL 文本约定；已有 DM 类型保护 | NULL/空串/DEFAULT/普通文本明确区分；长文本、JSON、日期时区、二进制预览；identity 控制 | 提高数据编辑正确性；中 |
| P1 | 常用 SQL 文件库与草稿恢复 | 当前 tabStore 是内存状态；未发现完整 SQL 库/查询历史闭环 | `.sql` 文件和目录、搜索、最近打开、未保存草稿恢复；查询历史可选且有上限 | 高频使用收益大；中 |
| P1 | AI 与当前编辑/执行现场联动 | 已有 @对象、多模型、Agent；工作现场契约仍待补齐 | 发送选区、解释错误、引用执行结果；绑定来源连接、Schema、文档版本及执行 ID | 增强现有 AI 的可用性；中 |

这些功能应复用既有执行正确性整改。SQL 预览、连接颜色或确认弹窗，不能解决提交 UNKNOWN、重复请求和并发覆盖本身。

## 2. 最值得参考的具体实现

### 2.1 结构编辑：保留原始定义，修改形成草稿

dbx 的结构模型同时保存原始元数据、编辑后的属性和待删除标记，DDL 返回有序语句及警告。这个设计适合 Data-Agent 的新建/已有表共用模型，能够明确区分重命名与删除重建。

建议实现：`TableDefinition → TableDraft → ChangePlan → ExecutionReceipt`。新建没有原始定义，已有表读取结构快照；执行前重新验证快照，执行后以数据库回读为准。前端编辑草稿，后端负责最终方言生成、校验和执行。

依据：[编辑模型与变更输出](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/table/tableStructureEditorSql.ts)、[后端 DDL 校验](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/crates/dbx-sql-schema/src/table_structure_sql/validation.rs)。

### 2.2 能力配置：以具体操作为单位，而非“支持某数据库”

dbx 将字段类型/默认值/可空、主键、索引等分别配置，并区分物理列重排与本地显示顺序。达梦有单独配置，但仍复用部分 Oracle 方言；其结构能力配置没有直接打开全部外键能力。不能据“支持达梦”推导全部结构操作都已完成或通过认证。

Data-Agent 应由插件返回能力及原因，叠加数据库版本、兼容配置、对象状态与当前权限；未知状态保持明确限制。达梦语法继续逐项验证，不直接把 Oracle 实现当作达梦实现。

依据：[表结构能力配置](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/table/tableStructureCapabilities.ts)、[数据编辑能力配置](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/database/databaseTableDataCapabilities.ts)。

### 2.3 表格保存：准备、检查和执行分开

dbx 数据编辑器会捕获保存快照、准备语句、检查定位条件，并处理只读及生产确认。可以借鉴这些阶段，但不应只复制其界面流程。

Data-Agent 建议增加预览接口，返回计划 ID、目标、操作列表、参数及风险；提交引用同一计划。预览失效、目标变化或草稿变化时重新准备。参数化执行继续保留，含敏感值的展示/复制有明确边界。运行时按实际影响行数检查冲突，不能只依赖执行前 COUNT。

依据：[保存状态与准备流程](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/composables/useDataGridEditor.ts)。

### 2.4 高频网格交互：小功能可以明显提高效率

建议按以下顺序添加：

1. 单元格详情：完整文本、JSON 格式化、十六进制、原始值与截断标识。
2. 明确的“设为 NULL”“使用默认值”，允许保存普通文本 `NULL`。
3. 复制选区为 TSV/JSON/INSERT；克隆行时可排除主键、自增和生成列。
4. 右键根据当前值生成 `= / != / LIKE / IS NULL` 条件；与当前页查找分别显示作用范围。
5. 外键跳转到关联表，复合外键用所有列构造条件，保留 Schema 和 NULL 语义。
6. 记住列宽/显示顺序/隐藏列，再增加多行粘贴和条件构建器。

Data-Agent 已使用 AG Grid，不必为了这些交互更换表格组件。大 LOB 的完整加载应单独设计限量读取，不能把现有预览当作原值。

依据：[网格功能说明](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/docs/content/docs/data-grid.cn.mdx)、[外键导航](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/dataGrid/dataGridForeignKeyNavigation.ts)、[列条件构建](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/dataGrid/dataGridColumnFilter.ts)、[DEFAULT 占位语义](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/dataGrid/dataGridDefaultPlaceholder.ts)。

### 2.5 元数据：同一对象共用加载与失效规则

dbx 按字段、索引、外键、约束等分项缓存，对执行中的加载也处理失效，避免旧请求重新写回已清理缓存。结构页按当前标签决定加载范围。

Data-Agent 首先统一身份和变更事件，修复专用删除/重命名路径；随后增加请求版本与按需加载。首期不必复制完整磁盘缓存体系，内存缓存和文件知识可以继续分开。

依据：[对象元数据缓存](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/metadata/objectMetadataCache.ts)、[结构页加载范围](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/table/tableStructureMetadataLoading.ts)。

### 2.6 AI：绑定来源现场，复用已有模型和 Agent

dbx 为编辑器选区、查询错误、对象树引用提供统一外部上下文请求，携带来源目标；错误解释引用实际执行过的 SQL。值得吸收的是“这段 SQL、这次执行、这个连接”的准确关联。

Data-Agent 首版可提供“解释选区”“解释本次错误”“将对象加入上下文”，保留当前 @对象功能，补文档版本、错误位置、执行标识、结果引用和过期响应处理。生成建议与查询执行使用不同工具边界；不需要同时扩充供应商和替换 Agent 框架。

依据：[统一外部上下文请求](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/ai/aiExternalContext.ts)。

## 3. 第二批值得规划的能力

| 能力 | dbx 参考 | Data-Agent 建议范围 / 前置条件 |
| --- | --- | --- |
| 同方言 Schema 对比 | 对象差异、可选择操作、部署脚本和依赖模型 | 先 DM 同版本/已认证组合，两表或两 Schema 的字段/主键/索引/约束；先只读比较和导出脚本，再接受控执行 |
| 表数据比较 | 指定键、列映射、增删改差异与同步计划 | 先比较限定范围的字典/配置表；验证键唯一性、精度、NULL；抽样不能冒充全量一致，之后再做同步 |
| 字段影响分析 | 以证据强度区分关系 | 复用外键、视图定义及现有 SQL 分析；数据库声明、解析依赖、同名猜测分别标记，不承诺覆盖应用/ETL |
| 执行计划可视化 | 查询编辑器独立计划入口 | Data-Agent 已有 DM explain 后端基础，先确认可信计划获取、结构化呈现和入口；AI 建议后置，不自动建索引 |
| MCP / CLI | 共享连接及统一策略 | 先独立只读工具面：列对象、查结构、受限查询、状态/取消；Java 仍掌握凭据和最终执行检查 |
| 桌面凭据管理 | 公开配置与敏感值分离、本机凭据库、迁移校验 | 接续既有文件模型加密与桌面计划，补系统凭据库和迁移失败恢复；无需因此引入 SQLite |

对应依据：[Schema 比较模型](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/schema/schemaDiff.ts)、[数据比较及键推断](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/dataGrid/dataCompare.ts)、[字段血缘边界](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/docs/content/docs/field-lineage.cn.mdx)、[编辑器及执行计划](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/docs/content/docs/query-editor.cn.mdx)、[MCP 后端策略](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/crates/dbx-core/src/ai/mcp_policy.rs)、[凭据与迁移说明](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/docs/content/docs/data-security-migration.cn.mdx)。

## 4. 保护机制如何适配当前项目

dbx 对只读、生产范围、普通危险操作和外部工具策略分别设定边界。值得借鉴这一分层，而非只增加“确认执行”按钮。

Data-Agent 建议首先引入连接环境和只读属性，在公共后端执行/对象操作/导入入口落实。环境名称只能辅助识别，不能凭名称自动扩大权限。生产范围至少包含明确连接、catalog/Schema，SQL 中显式引用其他目标也需检查。

第一版保持人工审阅生产 DDL，Agent 返回提案；后续若扩大受控写入，需要不可变请求、原子审批消费和 UNKNOWN 状态闭环。dbx 的临时解锁、全访问模式不是必须复制的首发能力。

依据：[生产与只读保护](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/docs/content/docs/production-safety.cn.mdx)、[AI SQL 分类](https://github.com/t8y2/dbx/blob/4a5f0e84bfdace6394bdb24d1c3fef4aa80fafd4/apps/desktop/src/lib/ai/aiSqlExecutionPolicy.ts)。

## 5. 不建议近期跟进的方向

- 一次扩展大量数据库、Redis/MongoDB 和消息队列等专项控制台。Data-Agent 的近期价值在 DM 方言和开发工作流，认证成本应集中。
- 插件市场、任意本机 CLI、Shell 工具、云同步和完整团队平台。它们需要额外部署、权限和维护体系，与已确认桌面单人范围不一致。
- 同期全面迁移 Rust/Tauri 后端、替换 Monaco/AG Grid、重写已有 ANTLR 分析器。dbx 的架构拆分可参考，语言和组件不必照搬。桌面外壳仍按现有方案选型。
- 自动执行生产修复、自动同步两个环境或保证一键恢复。比较结果、SQL 建议和补偿脚本仍需验证。
- 为对齐 dbx 而新增 SQLite、持久化完整聊天历史。SQL 文件库可用文件；可选查询历史与聊天历史是独立设置，保留期限和敏感字面量另行设计。

## 6. 建议下一轮任务

| 顺序 / 编号 | 任务 | 可验收结果 |
| --- | --- | --- |
| 1 / META-CAP-01 | 扩展 DM/MySQL 插件能力契约，统一对象身份和失效 | 界面与后端对能力一致；DDL 后树/详情/补全一致；旧请求不覆盖新状态 |
| 2 / GRID-SAFE-01 | 完成上一轮事务、并发、导入范围与 UNKNOWN 整改；增加同源写预览 | 预览与提交目标/内容一致，冲突和不确定结果不静默重提 |
| 3 / TABLE-DESIGN-01 | 完整建表及已有表字段设计器；主键/索引/约束分批接入 | 结构草稿可复核，DM 方言 SQL 经认证，执行后回读一致 |
| 4 / GRID-UX-01 | NULL/DEFAULT、单元格详情、复制、外键跳转和快捷筛选 | 类型和值不丢失，复合外键跳转正确，筛选范围明确 |
| 5 / WORKSPACE-01 | SQL 文件库、草稿恢复及选择性查询历史 | 重启恢复编辑内容；不自动重放 SQL；不引入完整聊天归档 |
| 6 / ASSIST-CONTEXT-01 | 选区与错误上下文绑定，优先实现解释和修复建议 | 切连接/改文档后旧响应失效，错误解释对应实际执行 SQL |
| 7 / DIFF-01 | DM 同方言结构只读比较和脚本导出 | 差异可追溯到真实结构，读取失败不当作对象缺失，危险操作明确 |

连接凭据和本地单人启动继续按 `DESKTOP-REFACTOR-PLAN.md` 推进；只读/生产保护应在首个真实写入版本前覆盖全部相关入口。已有 ER、导入导出、Agent、多模型和普通补全进入完善与验收，不重复立项。

关联：[上一轮表功能检查](TABLE-FEATURE-AUDIT-2026-10-25.md)、[桌面改造方案](DESKTOP-REFACTOR-PLAN.md)、[产品路线](PRODUCT-ROADMAP.md)。本轮只增加对比建议，不修改已确认的产品范围和业务代码。
