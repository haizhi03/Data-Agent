# 本地单人运行契约 v1

更新：2026-10-27。状态：VC-01 至 VC-06 已交付本机实现与夹具验收；默认仅本地运行、产物移除应用 PostgreSQL / pgvector，见 [VC-06](../VC06-IMPLEMENTATION-2026-10-27.md)；写入审批见 [VC-05b 记录](../VC05B-IMPLEMENTATION-2026-10-27.md)。Windows、真实模型 / 写入与桌面安装包待实机验收。版本变更应同时更新调用方、示例与验收。

产品范围：macOS / Windows，本地单人，JDK 21，无账号登录，无应用 PostgreSQL / SQLite，无完整聊天归档。数据库插件、连接池和执行语义继续复用。

## 1. 模式、身份与数据归属（VC-02）

- 配置键 `app.runtime.mode`：VC-06 起仅支持 `local`，也是未指定时的默认值；`server` 和拼写错误启动失败。前后端分别手动启动，不再手动切换 application 配置。前端连接失败时没有账号登录回退。
- 本地数据根配置键 `app.local.data-directory`：绝对路径，默认 `${user.home}/.data-agent/local`；桌面外壳可传入平台应用目录，不在业务代码中写死 macOS 路径。
- 本地主体在内部映射为 `userId=1`、`workspaceType=PERSONAL`、`ownerId=1`，所有组织字段为空。它是本地范围标识，不创建或查询账号行，不开放客户端指定该身份。
- 本地数据目录与旧账号 / 组织目录隔离；不因编号恰好相同读取另一身份的模型配置。显式迁移模型配置时须保留原密钥及凭证引用，本轮不做自动迁移。
- 每次启动生成不可预测的 `runtimeInstanceId`（UUID）和本机通信凭证。独立 Vite 页面通过固定地址 `http://127.0.0.1:8081/api` 直连，不需要宿主注入凭证。
- 本地 HTTP 只监听回环地址并校验来源。精确匹配允许来源的本机浏览器请求可直接访问；没有 `Origin` 的命令行或非浏览器请求仍须通信凭证。不接受转发头改写本机来源；local 启动拒绝非 NONE 的 `server.forward-headers-strategy`。
- 来源配置为 `app.local.allowed-origins` 精确列表，默认 `http://127.0.0.1:5174`；不接受 `null` 来源或通配符。合法浏览器预检不进入业务处理器。
- 非浏览器请求使用 `Authorization: Bearer <local-transport-token>`，不触发 Sa-Token 账号登录；重启轮换。无效凭证返回 HTTP 401，原因 `LOCAL_CLIENT_UNAUTHENTICATED`。
- 客户端携带非本地主体或组织范围时拒绝，不能借 `X-Org-Id`、`clientOrgId`、`clientWorkspaceType` 等扩权；后端仍检查连接与运行范围。
- Pi 后续使用按运行签发、可撤销的受限工具调用凭证；模型内容本身不能签发身份或授权，跨进程参数不自动成为可信 RequestContext。

VC-06 同时移除基础配置的活动 Spring profile 和应用 DataSource。部署 `application-*.yml`、SQL 迁移、Mapper 和旧文件日志资源不打包；原文件及旧数据库保留。个人配置、连接 / 模型存储格式不变。旧 server 的 Controller / Mapper 等源码仍有兼容引用，但未注册为本地 Bean，不是可选择的运行模式。

## 2. 能力响应（VC-02，能力随后续接入更新）

路由 `GET /api/runtime/capabilities` 已在 VC-02 实现，允许来源的本机浏览器可直接调用，其他 local 请求仍要求本机通信凭证。保留既有 `ApiResponse` 成功外壳：`code=200`、`message=ok`、`data` 为以下结构；真实值由已装配且可用的能力计算。

| data 字段 | 类型 / 值 | 含义 |
| --- | --- | --- |
| `contractVersion` | 整数 `1` | 响应契约版本 |
| `mode` | `LOCAL` | 当前运行模式；不由请求决定 |
| `runtimeInstanceId` | UUID 字符串 | 本次启动标识，不是认证凭证 |
| `accountLoginEnabled` | `false` | 不启用账号流程 |
| `organizationEnabled` | `false` | 不提供组织协作 |
| `chatHistoryPersistenceEnabled` | `false` | 不归档完整聊天 |
| `features.databaseWorkbench` | 能力状态对象 | 连接配置、元数据与手动查询链路 |
| `features.aiAssistant` | 能力状态对象 | 当前内存助手 |
| `features.knowledgeMemory` | 能力状态对象 | 文件知识能力 |
| `features.skills` | 能力状态对象 | 文件技能能力 |

能力状态对象为 `{ "state": "READY", "reasonCode": null }`。`state` 只能为 `READY`、`NOT_IMPLEMENTED`、`UNCONFIGURED`、`UNAVAILABLE`；非 READY 必须有稳定原因代码，界面自行翻译。分别表示可用、未接入、缺少必需配置和能力故障，不能混成一个空数组。

示例原因：`FEATURE_NOT_IMPLEMENTED`、`MODEL_NOT_CONFIGURED`、`LOCAL_STORE_UNAVAILABLE`。空连接列表不意味着工作台不可用，用户仍应能创建连接。能力响应不含数据根绝对路径、凭证、模型密钥或数据库行数据。

示例见 [local-capabilities.json](examples/local-capabilities.json)：已更新为 VC-05a 未配置模型时的能力状态，实例 ID 为合成值；知识及 Skills 尚未接入。

VC-02 四项能力均为 `NOT_IMPLEMENTED / FEATURE_NOT_IMPLEMENTED`；其他 `/api/**` 业务入口在认证和范围检查后返回 `409 / LOCAL_FEATURE_NOT_SUPPORTED`，不落入旧账号或数据库服务。当前 JSON 请求最大 1 MiB，拒绝重复字段、尾随内容和不合法 JSON（400 / LOCAL_REQUEST_INVALID）。此限制随真实业务接入验证，不表示连接或聊天已实现。

VC-03 已接入下节连接管理路由；其余业务入口继续按未接入处理。`databaseWorkbench` 仍为 NOT_IMPLEMENTED，因为元数据、手动查询和前端本地启动尚未贯通；连接配置可读写不等于完整工作台 READY。

VC-04 覆盖上述历史状态：`databaseWorkbench` 在文件仓储和凭证可读时为 `READY`，损坏时为 `UNAVAILABLE / LOCAL_STORE_UNAVAILABLE`；AI / 知识 / Skills 仍为 `NOT_IMPLEMENTED`。READY 表示支持连接管理、元数据、预览和下述只读查询，不承诺写 SQL、导入导出或 AI 已可用。

VC-05a 再更新：`aiAssistant` 没有可用模型 / 默认用途时为 `UNCONFIGURED / MODEL_NOT_CONFIGURED`；配置和凭证可用时为 `READY`，表示只读内存助手可用；文件或密钥故障为 `UNAVAILABLE / MODEL_MANAGEMENT_UNAVAILABLE`。能力检查不请求真实模型。知识、Skills 仍未接入；VC-05b 在 READY 助手中提供受限写入提议与确认，普通工作台和查询工具仍只读。

前端以能力决定加载功能，不再用账号 `accessToken` 是否存在代替本地就绪判断；能力接口不会替用户触发模型连接测试。

## 3. 连接文件与凭证引用（VC-03）

正式连接文件 `${app.local.data-directory}/connections.json`；锁文件为同目录稳定的 `connections.lock`。示例见 [connections-v1.json](examples/connections-v1.json)。

| 字段 | 约束 |
| --- | --- |
| `formatVersion` | 整数 1，未知格式拒绝写入，不静默降级 |
| `revision` | 非负修订号，每次成功提交增加；溢出时拒绝写入 |
| `nextConnectionId` | 正整数，单调分配，不复用删除后的编号；分配与写入在同一锁范围完成 |
| `connections` | 按 ID 排序的连接数组；ID、名称在本地工作空间内唯一 |
| 连接 `id` | 正 Long，JSON 数值不超过 `9007199254740991`；耗尽前拒绝新建，不换成字符串冒充兼容 |
| 连接 `version` | 从 1 开始，修改时增加，用于并发编辑检查 |
| `name` / `dbType` / `host` / `port` | 沿用当前含义与插件校验，名称不超过现有 100 字符限制，端口 1～65535 |
| `database` / `username` | 沿用当前含义，允许按插件要求省略 |
| `driverJarPath` | 安装机上的路径，不放开发者路径；桌面迁移时检查驱动是否存在 |
| `timeout` | 正整数秒，默认 30 |
| `properties` | 仅公开连接参数，沿用字符串映射；敏感参数由凭证组件处理 |
| `credentialRef` | 可空的不透明本地凭证引用，不是密码，不由模型解析 |
| `createdAt` / `updatedAt` | ISO-8601 UTC 时间字符串；接口对旧时间展示的兼容在 VC-03 处理 |

所有文件操作都需在预期的数据根中执行，验证格式、大小和标识；读到损坏文件时保留原件，返回故障。新文件默认 revision=0、nextConnectionId=1、空数组；“不存在”和“损坏”不是同一种状态。

写入顺序：获取 JVM / OS 写锁 → 重读文件 → 校验版本与变更 → 同目录唯一临时文件 → 完整写入与同步 → 原子替换。不得依靠原子替换本身防止并发覆盖，也不得在不支持时静默退化成半文件覆盖；具体平台支持由实际测试确认。

凭证由后端受控解析，只把解密后的最小内容交给实际连接建立流程。普通连接读取接口不返回 `credentialRef`、密码或敏感属性；可增加 `credentialConfigured` 布尔值。知识与模型上下文不接收连接密码。

配置与凭证跨文件提交时：先写新凭证，再原子发布新引用；配置失败则旧引用仍有效；只在新配置成功后回收旧凭证。允许清理暂时未引用的孤立凭证，不允许正式配置引用尚未写入的凭证。删除配置后再回收凭证。持久化和跨平台保护机制在 VC-03 实现，不能以普通 JSON 明文密码替代。

### 3.1 沿用接口与并发编辑

保留现有连接路由：`POST /api/connections/create`、`GET /api/connections`、`GET /api/connections/{id}`、`PUT /api/connections`、`DELETE /api/connections/{id}`，以及测试 / 打开 / 关闭入口；不在本批改写全部前端路由。

- 本地更新增加 `expectedVersion`；读取响应含 `version`，更新提交必须匹配，否则 HTTP 409、原因 `CONNECTION_REVISION_CONFLICT`。本地删除也携带 expectedVersion；调用方同步适配，旧 server 模式语义不在本批改变。
- 缺省或空 password 保持现有“不修改密码”的行为；明确清除使用新增 `credentialAction=REMOVE`；替换时使用非空 password，并在后端校验相互矛盾的输入。客户端不能把密码掩码作为新密码提交。
- 测试连接可接收只用于当次调用的临时凭证，测试本身不保存或覆盖已有凭证。
- VC-03 `/test` 可额外提供 `connectionId` 与 `expectedVersion`，在同一锁内读取已保存凭证快照。空 password 使用保存的密码，非空仅当次覆盖；没有 connectionId 时只测试输入配置，不接触仓储。读快照后即释放文件锁，网络测试不保存配置，期间配置变化不改变已取出的当次测试快照。
- 删除或修改目标连接，需关闭 / 失效旧活动连接并通知相关任务；不可让旧连接对象继续代表更新后的配置。
- 连接删除不把旧知识自动附到其他新连接，持久化 ID 不复用。

### 3.2 VC-03 的实际存储约束

- `revision`、`version`、`nextConnectionId` 同样限制为不超过 JavaScript 安全整数上限；到达上限后拒绝继续写入 / 分配，不回绕或切换为字符串。配置文件上限 8 MiB，连接数量上限 10,000；超限返回存储故障。
- 请求端口 1～65535、timeout 1～300 秒，检查当前插件是否支持 dbType。驱动路径必须绝对且保存 / 测试时存在；列表读取不因迁移后驱动暂缺而清空配置，实际打开失败会明确报错。
- JDBC 属性仅公开已知不含凭证的 allowlist：`useSSL`、`sslMode`、`useUnicode`、`characterEncoding`、`serverTimezone`、`connectTimeout`、`socketTimeout`、`allowPublicKeyRetrieval`、`zeroDateTimeBehavior`、`remarks`、`remarksReporting`、`useInformationSchema`（名称比较忽略大小写）。其他选项均进入加密凭证，不因名字看起来普通就明文保存。编辑时保留未提交的私密选项；`credentialAction=REMOVE` 清空密码及全部私密选项，不能同时提交新的密码 / 私密选项。
- 凭证保存于 `${data-directory}/.credentials/<UUID>.json`，使用 AES-256-GCM，绑定连接 ID 与引用；主密钥为该专用目录的 `master.key`，`initialized` 标记阻止密钥丢失后静默重建。不复用模型专属配置或旧账号目录。API 不返回凭证引用、密文或密钥。
- 目录与文件通过 POSIX 0700/0600 或 Windows owner-only ACL 保护，不支持权限或原子替换则失败。macOS 已实测；Windows ACL、锁与原子替换实现尚须在真实 Windows 验收。本批没有接入系统 Keychain / DPAPI，不声称密钥受系统凭证库保护。备份 / 恢复需保留整个本地数据根，不能只复制 connections.json 而丢弃凭证与密钥。
- 读取和写入均使用 JVM 互斥锁及稳定 OS 锁，等待上限 5 秒。打开池与同进程配置修改也在该锁内串行，防止旧池在配置更新后重新注册；锁等待超时返回 LOCAL_STORE_UNAVAILABLE。一次性测试不持锁访问网络。
- 更新、删除、关闭和退出会失效当前进程的旧池，并发布只含 ID / 版本 / 原因的变更事件。其他进程的修改在下一次打开 / 权限校验时检查版本并失效本进程旧池；没有实现跨进程即时取消广播。完整工作台与 Agent 任务取消仍须在 VC-04 / VC-05 验证。
- 跨文件提交失败时保留旧正式文件和旧引用；不确定是否发布的新密文对象保留为孤立文件，不盲目删除可能已被正式文件引用的凭证。原子替换失败不降级覆盖；目录 fsync 在不支持的平台不能提供强于该平台的断电保证。
- 响应时间统一为 ISO-8601 UTC 字符串，已有前端字符串字段继续兼容。前端编辑 / 删除携带读取时的 version；旧 server 响应没有 version 时维持原调用方式。本批没有启用前端的本地启动 / 登录替代流程。

### 3.2 本地工作台与开发启动（VC-04）

- 保留元数据 GET 路由与 SQL 补全 / 分析入口；`POST /api/db/sql/execute`、`execute-script`、`cancel` 复用原执行服务。连接变更事件取消对应执行并失效补全缓存，然后关闭旧池。
- local 模式在执行前检查整段脚本：只允许可解析的 SELECT / WITH 查询及有限内置函数，拒绝写语句、INTO、锁、序列取值、变量赋值、未知或限定名函数等。SQL 上限 262144 字符、100 条；预览页大小 1～10000。执行还受原服务的超时、行数与取消约束。受限语法也可能拒绝只读 SQL；不承诺支持任意 SELECT 函数。
- 本阶段只读批次统一归一为 `STEPWISE`，逐条查询并返回各自结果，不提供原子事务或一致性快照承诺；前端隐藏批次事务模式。整段脚本必须先通过只读校验，不能先执行开头查询再拒绝后续写语句。
- 后端拒绝旧控制器的写路由，返回 `409 / LOCAL_FEATURE_NOT_SUPPORTED`；前端隐藏写入、事务、导入导出和未接入 AI 的入口。JDBC 本地池同时设置 readOnly，它不是唯一的执行边界。
- 托管驱动位于 `<local-data>/drivers/<dbType>`；已有有效绝对路径仍可引用。下载先暂存再原子发布；删除只处理托管目录，引用中的驱动返回 `409 / LOCAL_DRIVER_IN_USE`，不存在返回 `404 / LOCAL_DRIVER_NOT_FOUND`。网络下载不是默认启动步骤。
- 后端使用 Maven 启动并固定监听 `127.0.0.1:8081`；前端使用 Vite 启动并固定为 `127.0.0.1:5174`，不需要额外启动或协调脚本。
- 前端先获取 capabilities 再加载本地工作台，公开 store 只保留已知能力字段。连接失败或 401 时停止本地调用，不进入旧登录或 token 刷新流程。
- local 模式使用仅控制台的 `logback-local.xml`，默认 INFO 级别。助手记录用户消息、AI 流式回复、工具调用与结果、终态及完整异常堆栈，便于本地调试；不因此恢复聊天历史数据库或自动记忆链路。

### 3.3 本地模型配置（VC-05a）

- 复用正式模型管理 `/api/ai/model-*`、`/api/ai/model-setups`、协议工厂、文件格式和 AES-GCM 凭证。页面为 `/local/models`，不经过账号设置父路由。
- 本地数据源为 `<local-data>/models/PERSONAL/1/models.json`，密钥为同根 `.keys`。本地装配在配置绑定后固定独立目录，不自动读取旧账号 / 组织模型目录或导入部署配置；旧配置及原密钥保留原样。
- 文件保护复用共享 PrivateFiles（POSIX / Windows ACL、锁、原子替换）；不能只复制模型 JSON 而丢弃对应密钥。当前端点规则仍为 HTTPS，普通 HTTP Ollama 和 Gemini 不是本批新增能力。
- 连接测试仅由用户操作触发，不在能力检查或普通保存时自动调用。真实厂商网络行为仍须独立验收。

## 4. 内存会话与运行（VC-05）

**VC-05a 已实现的只读子集：**

- `POST /api/local/conversations` 接受可空 connectionId / catalog / schema，固定本次对话目标并返回 conversationId / runtimeInstanceId；不创建账号或数据库会话行。
- `POST /api/local/chat/stream` 接受 conversationId、message、modelConfigId，复用 ChatResponseBlock SSE；`POST .../{id}/compact` 手动压缩，`POST .../{id}/cancel` 请求取消，`DELETE .../{id}` 关闭。完整前缀为 `/api/local/conversations`。
- 上述路由强制校验 `X-Local-Runtime-Id`；旧 `/api/chat/stream` 和历史恢复路由尚未接入。每个运行有独立 runId，模型终态使用 SUCCEEDED / FAILED / CANCELLED，存在未决提议时为 WAITING_CONFIRMATION；取消请求响应为 CANCEL_REQUESTED，不代表 SQL 已回滚。
- 会话上限 32，空闲 30 分钟后在后续访问时回收，活跃运行不因 TTL 被淘汰；同一会话一次只能推进一个运行。每次运行使用独立暂存历史，成功后原子提交，晚到回调不能覆盖新运行。
- 支持只读 Agent 工具；目标 ID / 连接版本 / catalog / Schema 由应用保存，模型参数不能扩权。一次查询最多 200 行 / 15 秒，运行最多 16 次模型调用 / 32 次工具执行。VC-05b 增加只提出操作、不执行的 propose_write；本地 Plan / 子 Agent 仍未开放。
- 历史限制为 256 条及保守字符预算（不超过 128000 和 memoryThreshold×2）；达到限制返回 LOCAL_CONTEXT_LIMIT。显式压缩只总结旧历史，保留原问题及最新完整一轮，失败保留原内容。

以下为完整 VC-05 的持续约束：

- 暂保留现有数字 `conversationId`，由后端内存注册表创建，不要求会话表记录。主体、范围、消息、压缩摘要及 token 状态均保存在内存。
- 每个会话归属当前 runtimeInstanceId 和工作空间；聊天 / 压缩 / 审批调用增加 `X-Local-Runtime-Id`，与当前实例不符则拒绝，不把旧 ID 静默解释为新会话。
- 每次调用有独立 `runId`，复用现有运行快照的语义；同一会话同一时刻最多一个推进中的运行，重复开始返回明确冲突。
- 运行上下文由应用恢复，包含允许连接 / catalog / Schema、模式、工具集合、模型用途快照和预算；范围以服务端记录为准，子 Agent 只能缩小。
- 活跃运行不因空闲 TTL 自动淘汰；显式关闭先请求取消，停止后释放上下文与临时授权。容量不足应拒绝新建，不悄悄挤掉执行中的会话。
- 重启不恢复消息、压缩摘要或审批。旧会话返回 HTTP 410、原因 `LOCAL_SESSION_EXPIRED`，前端新建空会话；实例不匹配原因 `LOCAL_RUNTIME_MISMATCH`。
- 取消请求已接受不等于 SQL 已回滚。成功、失败、取消和未知结果由真实执行状态决定，默认不持久化聊天内容或工具结果。

## 5. 写入提议与一次性授权（VC-05）

本节已由 VC-05b 实现。v1 仅支持一条受限 INSERT / UPDATE / DELETE（最多 32000 字符，参数列表为空），拒绝函数、子查询、注释、跨目标、多目标、批量、DDL 与事务控制。写入需明确选择 catalog 或 schema；服务端固定目标、连接版本和完整 SQL，不能由模型或确认请求替换。

- `GET /api/local/conversations/{id}/write-proposals` 返回当前内存会话的提议 / 结果列表，没有历史恢复。示例 JSON 均为响应 data 片段。
- `POST /api/permissions/write-executions/approve` 仅接受 `{conversationId, proposalId, decision}`，decision 为 APPROVE / REJECT；额外 SQL / 连接字段返回 400，旧 grantPreset / scopeType 返回 409 / LOCAL_FEATURE_NOT_SUPPORTED。
- 同一会话最多 16 个提议，旧终态可回收，旧 ID 不可重放。等待确认或执行写入期间阻止新模型运行 / 压缩；原模型 run 失败则撤销其未决提议。
- 状态为 PENDING、EXECUTING、SUCCEEDED、FAILED、CANCELLED、UNKNOWN、REJECTED、EXPIRED、INVALIDATED。SUCCEEDED 必须有 JDBC COMMITTED 证据；UNKNOWN 不自动重放，commit 响应丢失后不能靠 rollback 响应推断未提交。
- 30 秒限制为 JDBC 查询超时请求，取消不保证物理 SQL 立即停止。触发器、非事务表及外部副作用不能据 JDBC rollback 保证全部撤销；界面保留限制说明。
- 模型正常终态附 statistics：modelCalls / toolCalls / inputTokens / outputTokens / usageReports / usageComplete，以及 elapsedMs；缺少完整厂商用量时 usageComplete=false，不将未知用量解释为已知零。写入结果保留实际事务状态与耗时，均只存在内存。

第一版只提供用户确认的单次写入，不默认创建长期允许规则。界面不展示未实现的永久授权选项；本地接口收到此类选项时返回明确不支持。

1. 工具提出写入时，Java 保存不可变待确认操作并签发 `proposalId`，前端展示同一记录的目标和 SQL。示例见 [write-proposal-v1.json](examples/write-proposal-v1.json)。
2. 保留现有 `/api/permissions/write-executions/approve` 路由，本地模式改为提交 `proposalId` 和确认决定；SQL / 身份 / 连接不由审批请求重新定义。旧 server 实现的请求格式在切换本地调用方时单独处理。
3. proposalId 关联本地实例、会话、逻辑操作、目标连接及其版本、catalog / Schema、按原始顺序保留的 `statements`（各含 SQL 原文与参数）和执行约束；`sqlPreview` 仅用于展示，不把拼接后的预览重新拆分执行。`originRunId` 用于溯源：等待用户确认可能跨越两个模型调用，不能仅按旧模型 run 结束就误判提议已执行。
4. 用户确认后只授权该操作。若在同一会话的后续 run 继续，应用须显式恢复相同 proposal 上下文；后续模型响应不能自动继承任意旧授权，也不能只通过更改 SQL 再借用该授权。
5. 待确认提议及授权默认从提议创建起最多 5 分钟，执行前检查有效状态，再原子消费。关闭会话、取消该操作、重启、目标 / 配置版本或执行内容改变均失效。
6. 匹配使用完整执行内容，不能用正则折叠 SQL 空白，尤其不能改变字符串、注释或参数语义。必要的摘要使用确定序列化后的完整内容，不以预览截断文本参与授权。
7. 消费成功后即视为已尝试，失败或提交结果未知不自动返还授权；取消、重试和并发都不能使一次操作重复执行。数据库写入与本地内存不能承诺跨进程恰好一次语义。

新本地错误在既有响应外壳增加稳定 `reasonCode`，`data=null`、`message` 为可翻译说明。下表中的错误使用一致的 HTTP 状态及数值 `code`，不把业务失败包装成 HTTP 200。旧 server 接口不在 VC-01 全局重写；后续接入本地处理器时同时适配前端，新增原因码不依赖文案字符串判断。

| HTTP / code | reasonCode | 条件 |
| --- | --- | --- |
| 400 | `LOCAL_REQUEST_INVALID` | 字段、格式或相互矛盾的参数不合法 |
| 401 | `LOCAL_CLIENT_UNAUTHENTICATED` | 本机通信凭证缺失或失效 |
| 403 | `LOCAL_SCOPE_FORBIDDEN` | 伪造身份 / 组织范围或超出任务范围 |
| 404 | `CONNECTION_NOT_FOUND` / `WRITE_PROPOSAL_NOT_FOUND` | 当前范围内不存在资源 |
| 409 | `CONNECTION_REVISION_CONFLICT` / `LOCAL_RUNTIME_MISMATCH` / `LOCAL_SESSION_BUSY` | 版本、实例或运行推进冲突 |
| 409 | `WRITE_APPROVAL_REQUIRED` / `WRITE_PROPOSAL_MISMATCH` / `WRITE_APPROVAL_ALREADY_CONSUMED` | 缺少匹配授权、操作改变或授权已消费 |
| 409 | `LOCAL_FEATURE_NOT_SUPPORTED` | 请求了本地版本尚未提供的操作，例如长期授权 |
| 410 | `LOCAL_SESSION_EXPIRED` / `WRITE_PROPOSAL_EXPIRED` | 会话或提议已失效 |
| 503 | `LOCAL_STORE_UNAVAILABLE` | 文件损坏、未知格式、不可访问或无法安全提交；保留原文件 |
| 502 | `LOCAL_CONNECTION_FAILED` | 数据库 / 驱动连接失败，返回安全说明，不回显底层可能含凭证的异常文本 |

## 6. 语言、验证与撤回

当前 Plan 模式工具错误文案默认中文，与现有主 Agent 提示和工具错误映射一致；不在 VC-01 引入工具诊断的多语言分支。必须仍阻止实际工具调用，Agent 模式允许执行。接口稳定原因码与展示语言分开。

VC-02 验证本机认证、身份 / 组织提示、能力状态和上下文隔离；VC-03 验证连接文件、凭证、并发和重启；VC-05 验证会话隔离、真实执行范围、授权消费及关闭后的内容释放。macOS 和 Windows 分别提供实际证据。

VC-01 没有切换默认模式或改写用户文件。后续变更撤回时，先确认旧代码理解新文件格式；不认识格式应拒绝写入，不能清空文件。已发生的业务数据库写入不能靠代码回退撤销。
