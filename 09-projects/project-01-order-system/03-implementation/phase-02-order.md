# 业务状态切片：下单、支付、取消与幂等

已交付：`order.application.OrderApplication` + `order.interfaces.OrderHttpServer`。

## 交付内容

- **下单**：`placeOrder(userId, requestId, sku, qty, now)` → 幂等登记（`(userId, requestId)` 唯一 + 指纹 + 租约）→ 单事务提交订单/预扣/库存/流水/Outbox/审计 → 回写幂等结果；同键同参回放（replayed=true），异参 409 `IDEMPOTENCY_CONFLICT`。
- **支付/取消**：只有 `WAIT_PAY` 可迁移；`payOrder` 确认预扣（`locked→sold`）、`cancelOrder` 释放（`locked→available`）；竞争失败 409 `STATE_CONFLICT`（条件更新 `WHERE status='WAIT_PAY' AND version=?`），1 赢家 1 冲突。
- **认证明边界**：`IdentityMode.TEST_HEADER`（`X-User-Id` 测试注入）/ `TRUSTED_PRINCIPAL`（只认 `X-Authenticated-User`，缺省 401）；内部端点 `X-Internal-Token`。
- **错误语义**：400 `VALIDATION_ERROR`、401、403、404、409、422 `INSUFFICIENT_STOCK`。

## Gate（已通过）

- 支付/取消并发只有合法赢家；重复动作不重复消耗资源；非法参数 400；库存不足 422。
- 证据：`OrderHttpServer`（并发抢购、pay-cancel race）、`MysqlOrderStoreConcurrencyTest`（1205/1213 重试）。
