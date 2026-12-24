# 故障测试任务

已逐点注入以下故障并验证收敛（见 [ConfigStoreTest.java](../code/cfg/ConfigStoreTest.java) 与 [ConfigClient.java](../code/cfg/ConfigClient.java)）：

1. **版本冲突（并发发布同一期望版本）**：旧 `expectedVersion` 抛 `VersionConflictException`（HTTP 409 带 expected/actual），当前版本与值不变。
2. **非法配置值**：类型校验失败抛 `ValidationException`（HTTP 400），不改版本、不写审计。
3. **回滚到不存在版本**：抛 `IllegalArgumentException`（HTTP 400），版本不变。
4. **WAL 重放恢复**：关闭后重开同一 WAL 文件，当前版本/值/历史一致；未发布配置保持 v0。
5. **配置中心不可用（未知 key / 拉取失败）**：客户端抛明确异常并保留旧缓存可读（stale fallback），不让业务无配置可用。

Gate 结论：失败均不产生半成品状态，恢复依据为持久化版本与历史。

**边界**：故障由方法异常与并发 CAS 注入，未模拟真实 MySQL 死锁、磁盘损坏或跨进程推送丢失。
