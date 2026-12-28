# 代码入口

[ConfigVersionDemo.java](ConfigVersionDemo.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。

`java 09-projects/extension-config-platform/code/ConfigVersionDemo.java`

## 配置中心工程切片（JDK 21，零第三方依赖）

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 模型 | [ConfigModels.java](cfg/ConfigModels.java) | `ConfigType`（STRING/INT/BOOL/JSON）与类型校验、`ConfigVersion`、`ConfigEntry`（含 `history` 与 `initialValue`）、审计条目、版本冲突/校验异常 |
| 存储 | [ConfigStore.java](cfg/ConfigStore.java) | 创建/发布（乐观锁 `expectedVersion`，冲突抛 `VersionConflictException`）、回滚（发布新版本，历史只增不删）、审计、WAL 重放 |
| 客户端 | [ConfigClient.java](cfg/ConfigClient.java) | 本地缓存 + 版本增量刷新、订阅回调、获取失败保留旧缓存 |
| HTTP 端点 | [ConfigHttpServer.java](cfg/ConfigHttpServer.java) | JDK `HttpServer` + 有界线程池：`POST /configs`、`GET/PUT /configs/{key}`、`POST /configs/{key}/rollback`、`GET /configs/{key}/audits`；内建端到端用例 |
| 专项验收 | [ConfigStoreTest.java](cfg/ConfigStoreTest.java) | 版本单调递增、CAS 冲突、类型校验、回滚生成新版本且保留历史、审计、WAL 重放 |
| 审查回归验收 | [ConfigSafetyRegressionTest.java](cfg/ConfigSafetyRegressionTest.java) | WAL 失败不污染内存、审计重放、特殊字符编码、残缺尾记录截断、快照隔离、严格 JSON、8 线程并发客户端 |

## 一致性/安全修复点

- **WAL 先写后改内存**、字段 base64 编码、循环写完整 buffer、启动截断残缺尾记录、重放恢复审计。
- `get()` 返回 `snapshot()` 防御性拷贝，外部改不到存储内部状态。
- JSON 做严格语法校验（递归下降），不再只看首尾括号。
- HTTP 写操作要求 `X-Admin-Token`；请求体上限 64KiB（413）；审计 `operator` 取 `X-Operator` 头，请求体 operator 仅 `(claimed)` 兜底。
- `ConfigClient` 线程安全结构 + 刷新串行化；`lastSyncVersion(key)` 按 key 记录（不是全局游标）；listener 异常隔离。
- WAL 写入/force 失败后 fail-stop（`walBroken()`，拒绝后续写入）；`create()` 返回快照。
- HTTP 请求体严格 JSON 解析（拒绝畸形/嵌套/未闭合/非法转义）；转义引号/反斜杠正确还原。

## 当前边界

单进程（存储层内部锁）+ WAL 持久化替身；**未接入真实 MySQL、注册中心/长连接推送、客户端跨进程部署与多实例分布式订阅**。
