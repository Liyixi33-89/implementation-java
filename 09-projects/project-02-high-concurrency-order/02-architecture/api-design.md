# API 与事件契约任务

状态：已交付本地 HTTP 端点（`SeckillHttpServer`：`/seckill/reserve`、`/seckill/result/{no}`、订单 pay/cancel、`/internal/reconcile`、`/internal/rebuild`，按 docs/03 §4.3 返回语义）；真实网关与跨进程部署仍为 planned。

定义请求校验、认证权限、requestId/请求指纹、状态查询、错误码；接受异步请求后应可查询最终结果。

事件含 eventId、业务号、版本、时间与 TraceId；版本缺口重试/回查，不让旧事件覆盖新状态。
