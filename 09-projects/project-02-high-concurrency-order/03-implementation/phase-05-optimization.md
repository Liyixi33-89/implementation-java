# 性能与故障治理切片：跨进程、拓扑与网关

已交付：`SeckillMultiProcessNode`、`ServiceRegistry`、`SeckillGateway`、`RedisTokenBucketRateLimiter`、`RegistryWatcher`、压测入口。

## 交付内容

- **跨进程多实例**：`SeckillMultiProcessNode`（3 个独立 JVM 共享 MySQL+Redis）——30 用户跨节点抢 15 件恰好 15 成功；同用户跨节点只 1 条预扣；对账 0 差异。
- **服务注册中心**：注册/心跳/健康探测摘除/peer 同步/快照与 MySQL 持久化/SSE 推送；`RegistryWatcher` 订阅缓存 + 断线重连；`setStrictConsistency` 缓存与注册中心严格比对。
- **网关**：轮询路由、失败重试、五维限流（接口→活动→用户→IP→全局，**顺序短路**）、路径归一化、`RedisTokenBucketRateLimiter` 跨实例共享桶（故障策略 `ALLOW/DENY/FALLBACK_LOCAL`，默认 `DENY`）。
- **安全边界**：`X-Authenticated-User` 优先、`setRequireAuthenticatedUser` 401、`X-Forwarded-For` 仅可信代理内解析、本地窗口 TTL+容量上限。
- **拓扑与压测**：Redis Cluster/Sentinel 路由与故障切换、MySQL 主从复制、单机 vs Cluster 吞吐对照、本地/真实 Redis 栈压测。

## Gate（已通过）

- 跨进程、拓扑、主从、网关多实例、共享限流、订阅缓存/重连等专项示例（见 `examples.json` 与 `04-testing/test-cases.md`）。
- 压测报告只填实测输出，未测项不填数字。

## 仍未完成（planned）

- 限流桶按任意业务 key 配置化；真实认证授权层（OAuth/登录）。
