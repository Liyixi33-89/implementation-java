# 故障测试任务

已逐点注入以下故障并验证恢复收敛（见 `WalOrderStore.java` 与 `OrderApplication.java`）：

1. **模拟业务提交后、幂等状态回写前中断**：`commitOrder(..., crashAfterCommitBeforeIdem=true)` 写完 WAL 后，在同一个 JVM 创建新 `WalOrderStore(wal)` 重放 → 租约过期后返回 `NEEDS_RECOVERY` → `recoverIdempotency()` 反查重放出的订单并返回 `BACKFILLED` → 后续同键同参回放原单号（不重复扣库存）。
2. **Outbox 投递成功但确认前宕机 + 旧 worker 迟到确认**：`relayOutbox("w1", ..., crashBeforeConfirmOnFirst=true)` 消费端已落库但未 `confirmOutbox` → 租约到期后 `w2` 重新 claim 并重投，消费端按 `eventId` 幂等跳过（`deliveredDuplicate=1`）；此时旧 worker `w1` 迟到调用 `confirmOutbox("EVT-1", "w1")` 被 owner 条件拒绝返回 `false`。
3. **重启前后对账闭环**：上述故障恢复后执行 `reconcile()`，确认库存守恒、预扣明细与消费记录 0 差异，且强审计记录完整落盘。

**边界声明**：故障由单进程代码钩子和 WAL 文件重放注入，未模拟真实容器 `SIGKILL`、磁盘半页写损坏与跨机网络分区。
