# 架构

先单机版本化配置，再分布式订阅；只做扩展，不默认引入注册中心全家桶。

## 已实现的架构（代码路径）

| 层 | 实现 | 代码 |
| --- | --- | --- |
| 领域模型 | `ConfigType`（STRING/INT/BOOL/JSON）类型校验、`ConfigVersion`、`ConfigEntry`（含历史与初始值）、审计、冲突/校验异常 | `code/cfg/ConfigModels.java` |
| 存储 | 乐观锁发布（`expectedVersion` 冲突 409）、回滚生成新版本且保留历史、审计、WAL 重放 | `code/cfg/ConfigStore.java` |
| 客户端 | 本地缓存 + 版本增量刷新、订阅回调、拉取失败保留旧缓存 | `code/cfg/ConfigClient.java` |
| 接入层 | JDK `HttpServer` + 有界线程池：`POST /configs`、`GET/PUT /configs/{key}`、`POST /configs/{key}/rollback`、`GET /configs/{key}/audits` | `code/cfg/ConfigHttpServer.java` |
| 验收 | 版本单调递增、CAS 冲突、类型校验、回滚、审计、WAL 重放 | `code/cfg/ConfigStoreTest.java` |
| 审查回归 | WAL 失败不污染内存、审计重放、特殊字符编码、残缺尾记录截断、快照隔离、严格 JSON、8 线程并发客户端 | `code/cfg/ConfigSafetyRegressionTest.java` |

## 真实验证过的能力（本地零依赖，`run_examples.py` 门禁）

- 10 线程并发发布同一 `expectedVersion` → 恰好 1 成功 9 冲突（409），最终版本 v3。
- 回滚以「发布新版本」落地，历史只增不删。
- 类型校验失败/版本冲突不改版本、不写审计；WAL 重开后版本/值/历史/审计一致。
- 客户端拉取失败保留旧缓存（stale fallback）；8 线程并发刷新只回调 1 次。
- WAL 失败（目录不可写）→ 内存版本/值/审计不变；残缺尾记录启动截断不失败；含 tab/换行/中文的值重放原样；`get()` 快照隔离；严格 JSON 拒绝 `{invalid}`。
- HTTP：无 `X-Admin-Token` 401、超大请求体 413、审计 operator 来自 `X-Operator`。

## 仍未完成

- 真实 MySQL 存储、长连接/推送订阅（当前客户端按版本拉取）、多实例分布式订阅。
- 当前为单进程 + WAL 持久化替身；**不等于分布式配置中心**。

## 状态定义

`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查真实环境验证证据 · `planned` 尚未实现。
当前：模型/存储/客户端/HTTP/WAL = implemented + tested；真实 MySQL/推送订阅 = planned。

## 实施设计五条时序

正常、重复、超时、宕机、补偿五条时序，标数据所有者与事务边界（见各阶段文档）。
