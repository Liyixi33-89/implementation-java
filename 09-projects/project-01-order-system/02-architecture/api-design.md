# API 与事件契约任务

状态：已交付本地 HTTP 端点（JDK `HttpServer`：`POST /api/orders`、`/orders/{no}`、`pay`/`cancel`、`/api/skus/{sku}`、Outbox relay、reconcile）；**认证边界已实现**（`IdentityMode.TEST_HEADER` 测试注入 / `TRUSTED_PRINCIPAL` 只认 `X-Authenticated-User`；内部端点 `X-Internal-Token` 校验）；**跨进程部署已实现并验证**（`MultiProcessNode`，3 JVM 共享 MySQL）。真实网关/生产认证层（OAuth/登录）仍为 planned。

定义请求校验、认证权限、requestId/请求指纹、状态查询、错误码；接受异步请求后应可查询最终结果。

事件含 eventId、业务号、版本、时间与 TraceId；版本缺口重试/回查，不让旧事件覆盖新状态。
