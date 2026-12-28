# 业务规则

## 订单

- **下单**：`userId` + `Idempotency-Key` 幂等；同键同参回放原单（200），同键异参 409 `IDEMPOTENCY_CONFLICT`。
- **金额**：服务端按 SKU 单价计算 `totalAmountCents`，不信任客户端传的金额。
- **状态机**：`WAIT_PAY → PAID`（支付）、`WAIT_PAY → CANCELLED`（取消）；终态不可再迁移；支付后不可取消；取消后不可支付。
- **竞争**：支付/取消并发只有 1 个赢家，另一个返回 409 `STATE_CONFLICT`（条件更新 `WHERE status='WAIT_PAY' AND version=?`）。
- **归属**：操作者只能访问自己的订单（`userId` 必须匹配，否则 403/404 语义）。

## 库存（SKU）

- **守恒**：`available + locked + sold = total`，任一不得为负（`ck_sku_conservation`）。
- **下单锁定**：`available → locked`（条件更新 `WHERE available >= qty`）；不足返回 422 `INSUFFICIENT_STOCK`。
- **支付确认**：`locked → sold`；**取消释放**：`locked → available`（`locked` 不足说明状态异常）。
- **流水**：`stock_ledger` 记录每次变动（`RESERVE`/`CONFIRM`/`RELEASE`），唯一键 `(orderNo, action)` 防重复。

## 幂等

- 幂等记录状态机：`CLAIMED → SUCCEEDED / FAILED_RETRYABLE / FAILED_TERMINAL`，带 `expectedVersion`/租约。
- 业务唯一键 `uk_order_user_request(user_id, request_id)` 是最后防线（即使幂等记录异常也不会重复成单）。
- 处理中（CLAIMED 且租约未过期）不重复执行；租约过期走恢复核查（先反查业务是否已成功）。

## Outbox 与对账

- 业务事实与 Outbox 事件**同一本地事务**提交（订单、库存、预扣、流水、Outbox、审计）。
- Outbox 领取用 `FOR UPDATE SKIP LOCKED`（多 worker 不重复、不阻塞）；确认按 owner；未确认可重投，按 `eventId` 幂等消费。
- 对账检查订单、预扣、库存与流水一致；发现差异不自动改事实。

## 认证边界（Demo 语义，非生产认证）

- 默认 `IdentityMode.TEST_HEADER`：`X-User-Id` 是**测试身份注入**（客户端可伪造）。
- `TRUSTED_PRINCIPAL`：只接受认证层注入的 `X-Authenticated-User`，缺省 401。
- 内部管理端点（`/api/internal/**`）：`X-Internal-Token` 校验；未配置令牌时只允许回环访问。

## 不变量

- 库存不为负且守恒；重复动作不重复生效；过期执行者/旧 token 不能提交；未知超时先查事实再决定重试。
- 规则变更需更新测试与技术决策，不允许只改状态字符串。
