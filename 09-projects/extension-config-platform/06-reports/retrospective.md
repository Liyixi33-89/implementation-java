# 复盘报告

状态：**本地切片阶段已复盘**。真实 MySQL 与分布式订阅未验证，不作为整项目最终验收。

## 交付

- [代码入口](../code/README.md)：`cfg` 包（`ConfigModels`、`ConfigStore`、`ConfigClient`、`ConfigHttpServer`、`ConfigStoreTest`）+ 保留的 `ConfigVersionDemo.java`。
- **已实现**：类型化校验、乐观锁版本发布（409 冲突）、回滚生成新版本并保留历史、审计、客户端缓存/订阅/陈旧回退、HTTP 管理端点（`POST /configs`、`GET/PUT /configs/{key}`、`POST /configs/{key}/rollback`、`GET /configs/{key}/audits`）、WAL 重放。
- **未实现**：真实 MySQL、注册中心/长连接推送、多实例分布式订阅、压测。

## 失败/根因（本地开发期）

- 回滚到 v0 时取到的是当前值而非初始值 → `ConfigEntry` 增加 `initialValue` 字段并在回滚 v0 时使用。
- 初始值未走类型校验（创建 `INT` 配置传 `abc` 返回 201）→ `ConfigEntry` 构造时调用 `ConfigValue` 校验。
- 测试用 `history.containsKey(1)` 匹配 `Map<Long,...>` 失败 → 改用 `1L`。
- 审计条数多算了一次校验失败 → 校验失败与版本冲突不记审计，断言改为 5 条。

## 未解决风险与后续

- 单进程锁 + WAL 不证明多实例乐观锁并发；需真实 MySQL 重新验证。
- 无压测数据，不填 QPS/P99 数字。
