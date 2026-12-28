# 配置版本：乐观锁发布、回滚、审计

已交付：`cfg.ConfigStore`（`create` / `publish` / `rollback` / `latest` / `audits` / WAL）。

## 交付内容

- **乐观锁发布**：`publish(key, expectedVersion, operator, newValue, comment, nowMs)`；`expectedVersion != currentVersion` → `VersionConflictException`（HTTP 409）。
- **回滚 = 发布新版本**：`rollback(key, expectedVersion, targetVersion, ...)` 生成 `currentVersion+1`，历史只增不删；`targetVersion=0` 回初始值。
- **审计**：`CREATE`/`PUBLISH`/`ROLLBACK` 各记一条 `AuditEntry`（from→to、operator、comment、atMs）；校验失败与版本冲突不记审计。
- **WAL**：先写 WAL 再改内存（写失败不污染内存）；字段 base64 编码（制表符/换行/中文原样还原）；循环写完整 buffer；重放恢复配置+历史+**审计**；残缺尾记录截断后继续。
- **并发**：`synchronized(lock)` 保证版本号单调；10 线程同 `expectedVersion` 并发发布恰好 1 成功 9 冲突（`ConfigStoreTest` / `ConfigHttpServer`）。

## Gate（已通过）

- 发布版本单调递增；旧版本冲突 409；非法值 400 且不改版本；回滚生成新版本且历史保留；重开后版本/值/历史/审计一致。
- 证据：`ConfigStoreTest`、`ConfigSafetyRegressionTest`。
