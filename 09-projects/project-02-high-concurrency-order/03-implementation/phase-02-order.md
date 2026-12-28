# 业务状态切片：意图优先预扣、支付/取消、跨系统释放

已交付：`seckill.SeckillService`（协议 + 恢复矩阵 + 对账 + 重建）。

## 交付内容

- **意图优先主链路**：短事务 A 落 `INIT` → Redis Lua 原子预扣 → 短事务 B 置 `RESERVED` → DB 锁定建单（`lockInDb`）→ `SEC_ORDER_CREATED` Outbox。
- **支付/取消**：`pay()` = `payWithEvent`（状态+库存+流水+Outbox 同事务）；`cancel()` = `cancelWithEvent` + `releaseToRedis`（失败停 `REDIS_RELEASE_PENDING`）。
- **跨系统释放状态机**：`Order.releaseState` `NONE → DB_RELEASE_COMMITTED → REDIS_RELEASE_PENDING → REDIS_RELEASED`；`recover()` 补归还、`reconcile()` 登记 `REDIS_RELEASE_PENDING`（不凭 DB 流水判定 Redis 已归还）。
- **崩溃恢复矩阵**：INIT 未过期重试预扣、INIT 有 receipt 推进、receipt 丢失 → `RECONCILING`、RESERVED 补锁定、WAIT_PAY 超时取消并归还。
- **对账**：边界（未冻结/无在途/四段可读）→ 逐笔核对 → 首次只登记，第二轮按 A/B/C 分级修复；`STOCK_TOTAL_MISMATCH` 转人工。
- **重建**：epoch+1 冻结 → 等在途收敛 → 快照 → 新 epoch 写 Redis → 校验归属等式 → 恢复 ACTIVE；失败保留冻结（fail-closed）。

## Gate（已通过）

- 正常/重复/冲突/售罄语义；崩溃点（INIT/REDIS/LOCK 后）恢复幂等；旧 epoch 拒绝；30 抢 10 恰好 10 成功 20 售罄；对账 0 差异。
- 证据：`SeckillSliceTest`、`SeckillService`、`SeckillRebuildTest`、`CancelOutboxConsistencyDemo`。
