# 消息切片：Outbox 与真实 RocketMQ 投递消费

已交付：Outbox 表 + `seckill.SeckillMqDemo`（真实 RocketMQ 5.3.1）。

## 交付内容

- **Outbox**：`SEC_ORDER_CREATED` / `SEC_ORDER_PAID` / `SEC_ORDER_CANCELLED` 事件与业务状态**同事务**写入（`payWithEvent`/`cancelWithEvent`）；`event_id` 主键防重（`INSERT IGNORE`）。
- **中继领取**：`claimOutbox(owner, now, leaseMs, limit)` 用 `FOR UPDATE SKIP LOCKED`（`PENDING` 或租约过期的 `CLAIMED` 可领取）；确认按 owner（`confirmOutbox` 只允许当前 owner）。
- **真实 RocketMQ**：`SeckillMqDemo`——从 Outbox claim → 发到 `seckill_order_events_<ts>` → 消费者按 `eventId` 幂等（重复确认返回 false）→ 确认 Outbox；未确认可重投。
- **降级约定**：RocketMQ NameServer 不可达 → 输出 `SKIP` + 离线 topic/message 模型校验，不伪造 MQ 结果。

## Gate（已通过）

- `SeckillMqDemo`（真实 RocketMQ）：`SEND_OK`、消费 1 条、重复确认幂等 false。
- Outbox 生命周期（`SeckillSliceTest.outboxLifecycle`）：claim 互斥、错误 owner 不可确认、确认后不可再 claim。
- 未启动 RocketMQ 时输出 `SKIP` + `PASS ... offline`（不计入真实集成 PASS）。
