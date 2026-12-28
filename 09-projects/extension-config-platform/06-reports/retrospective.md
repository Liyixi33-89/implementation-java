# 复盘报告

状态：**本地切片阶段已复盘**。真实 MySQL 与分布式订阅未验证，不作为整项目最终验收。

## 交付

- [代码入口](../code/README.md)：`cfg` 包（`ConfigModels`、`ConfigStore`、`ConfigClient`、`ConfigHttpServer`、`ConfigStoreTest`、`ConfigSafetyRegressionTest`）+ 保留的 `ConfigVersionDemo.java`。
- **已实现**：严格 JSON 类型校验、乐观锁版本发布（409 冲突）、回滚生成新版本并保留历史、审计、客户端缓存/订阅/陈旧回退、HTTP 管理端点（`POST /configs`、`GET/PUT /configs/{key}`、`POST /configs/{key}/rollback`、`GET /configs/{key}/audits`）、WAL 重放。
- **审查修复（CFG 系列）**：WAL 先写后改内存、审计重放、base64 字段编码、循环写完整 buffer、残缺尾记录截断、`get()` 快照拷贝、严格 JSON、HTTP `X-Admin-Token` / 64KiB 上限 / `X-Operator` 可信 operator、客户端线程安全 + `lastSyncVersion`。
- **未实现**：真实 MySQL、注册中心/长连接推送、多实例分布式订阅、压测。

## 失败/根因（本地开发期）

- 回滚到 v0 时取到的是当前值而非初始值 → `ConfigEntry` 增加 `initialValue` 字段并在回滚 v0 时使用。
- 初始值未走类型校验（创建 `INT` 配置传 `abc` 返回 201）→ `ConfigEntry` 构造时调用 `ConfigValue` 校验。
- 测试用 `history.containsKey(1)` 匹配 `Map<Long,...>` 失败 → 改用 `1L`。
- 审计条数多算了一次校验失败 → 校验失败与版本冲突不记审计，断言改为 5 条。
- WAL 重放时字段被 base64 编码但未解码 → 重放统一解码所有字段。
- WAL 字段用空格替换 tab/换行改变原值 → base64 编码；WAL 失败时内存已改 → 先写 WAL 再改内存。
- `ConfigStore.get()` 暴露内部可变对象 → 返回 `snapshot()` 防御性拷贝。

## 未解决风险与后续

- 单进程锁 + WAL 不证明多实例乐观锁并发；需真实 MySQL 重新验证。
- 无压测数据，不填 QPS/P99 数字。
