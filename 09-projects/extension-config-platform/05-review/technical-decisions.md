# 技术决策记录

## ADR-001：回滚 = 发布新版本，不删历史（2026-12-24）
- **问题**：回滚若直接删除/覆盖历史版本，会丢失审计追踪并让在途客户端拿到跳变版本号。
- **决定**：`rollback(key, expectedVersion, targetVersion)` 生成 `nextVersion = current + 1`，值取目标版本值；历史 `history` 只增不删；审计记录 `ROLLBACK`。
- **证据**：`ConfigStoreTest` 验证 v0 → v3、v1 → v4 且 `history` 保留 v1..v4。
- **代价**：配置历史行数随发布与回滚增长，需要按时间归档。

## ADR-002：乐观锁版本号（expectedVersion）防并发覆盖（2026-12-24）
- **决定**：每次发布必须携带 `expectedVersion`，不匹配抛 `VersionConflictException`（HTTP 409 带 expected/actual）；存储层内部锁串行保证版本单调。
- **证据**：10 线程并发发布同一期望版本 → 1 成功 9 冲突，最终版本 v3。
- **撤销条件**：接入真实 MySQL 时以 `UPDATE ... WHERE version = ?` 影响行数 0 判定冲突。

## ADR-003：类型化校验 + 客户端保留旧缓存（2026-12-24）
- **决定**：`ConfigType`（STRING/INT/BOOL/JSON）在创建与发布都校验；客户端拉取失败抛明确异常但保留旧缓存（stale fallback），业务需有默认值兜底。
- **边界**：当前为单进程 + WAL 替身；未实现注册中心/长连接推送、多实例分布式订阅。
