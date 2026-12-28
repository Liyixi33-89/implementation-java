# 消息切片：Outbox 与对账

已交付：Outbox 表 + `relayOutbox` + `reconcile`。

## 交付内容

- **Outbox 与业务同事务**：下单/支付/取消把事件写入 `outbox_event` 与业务状态同一事务提交；`eventId` 主键防重（`INSERT IGNORE`）。
- **中继领取**：`claim` 用 `FOR UPDATE SKIP LOCKED`（多 worker 不重复、不阻塞）；租约过期可被重新领取；确认按 owner（`confirm`，错误 owner 0 行）；未确认可重投。
- **消费幂等**：`consumed_event` 唯一键按 `eventId` 去重（重复投递只生效一次）。
- **对账**：检查订单、预扣、库存与相关流水一致；发现差异不自动改事实。
- **未接真实 MQ**：项目一没有接 RocketMQ/Kafka（真实 MQ 投递以项目二 `SeckillMqDemo` 为准）；Outbox 用中继 + 消费幂等模型验证。

## Gate（已通过）

- Outbox 领取/确认/消费幂等（`MysqlOrderStore` 自测、`MysqlOrderStoreConcurrencyTest` 4 连接 SKIP LOCKED）。
- 对账 0 差异；`OrderHttpServer` 内部 relay/reconcile 端点。
