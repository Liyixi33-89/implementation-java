# 基础切片：领域模型与分层工程

已交付（零依赖，JDK 21）：`order.domain.OrderDomain`、`order.application.OrderApplication`、`order.interfaces.OrderHttpServer`、`OrderLifecycleDemo`。

## 交付内容

- **模型**：`OrderRecord`（订单号/用户/SKU/数量/金额/状态/版本）、`SkuStock`（`available/locked/sold` 守恒）、`ReservationRecord`、`IdempotencyRecord`（状态机 + 租约）、`OutboxEvent`、`StockLedger`、`AuditLog`。
- **领域规则**：服务端计价、库存守恒校验、状态机（`WAIT_PAY → PAID/CANCELLED`）、幂等指纹（同键同参回放，异参 409）。
- **端口**：`OrderStorePort` 抽象（`WalOrderStore` 零依赖替身 + `MysqlOrderStore` 真实适配器）。
- **HTTP 接入**：JDK `HttpServer` + 有界线程池；`POST /api/orders`、`GET /api/orders/{no}`、`pay`/`cancel`、`GET /api/skus/{sku}`、内部 `outbox/relay`、`reconcile`。

## Gate（已通过）

- 合法/非法/重复/冲突请求都有行为断言。
- 证据：`OrderLifecycleDemo`、`OrderDomain` 自检、`OrderHttpServer` 端到端（401/400/201/200/403/409/422）。
