# API 与事件契约任务

状态：已交付本地 HTTP 端点（`SeckillHttpServer`：`/seckill/reserve`、`/seckill/result/{no}`、订单 pay/cancel、`/internal/reconcile`、`/internal/rebuild`，按 docs/03 §4.3 返回语义）；
**网关与跨进程部署已实现并本地验证**（`SeckillGateway` 路由/重试/限流、`ServiceRegistry` 服务发现、`SeckillMultiProcessNode` 3 JVM 共享 MySQL+Redis），见 [code/README](../code/README.md) 与 [测试用例](../04-testing/test-cases.md)。

**仍未完成**：真实认证授权层（OAuth/登录）、内部端点的真实令牌鉴权、网关限流按任意业务 key 配置化。

定义请求校验、认证权限、requestId/请求指纹、状态查询、错误码；接受异步请求后应可查询最终结果。

事件含 eventId、业务号、版本、时间与 TraceId；版本缺口重试/回查，不让旧事件覆盖新状态。

## 状态定义

`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查真实环境验证证据 · `planned` 尚未实现。
