# 架构

先单体建模再三业务服务；MQ 至少一次，Redis 非权威资金/库存账本，不假装跨系统原子。

> ⚠️ 历史陈述已过时：早期版本写「当前代码仅验证单进程规则，不提供 HTTP、持久化或跨进程安全」。
> 该描述与当前代码不符（HTTP 端点、真实 MySQL 持久化、Redis 脚本适配器、RocketMQ Outbox、跨进程 3 JVM 均已落地）。
> 详见下方「已实现的架构」与 [状态定义](#状态定义)。

## 已实现的架构（代码路径，均有对应源码）

| 层 | 实现 | 代码 |
| --- | --- | --- |
| 领域规则 | 意图优先预扣、幂等指纹、库存守恒、状态机、对账 A/B/C 分级、epoch/fencing 重建 | `seckill/SeckillModels.java`、`SeckillService.java` |
| 持久化端口 | `SeckillStorePort` 抽象；两种实现共享同一 Service | `seckill/SeckillStorePort.java` |
| 本地替身存储 | 内存 + Append-Only WAL（离线、可重放） | `seckill/SeckillStore.java` |
| 真实持久化 | MySQL 8.0 InnoDB（7 表、条件更新、`FOR UPDATE SKIP LOCKED` Outbox、1213/1205 重试） | `seckill/MysqlSeckillStore.java` + `seckill_schema.sql` |
| 库存存储 | 内存替身 `InMemoryStockStore`、真实 Redis RESP+Lua `RespStockStore`、Cluster 路由 `ClusterStockStore`、Sentinel 发现/重连 `SentinelStockStore` | `seckill/` 同目录 |
| 消息出站 | Outbox 表 + 真实 RocketMQ 5.3.1 投递/消费（`SeckillMqDemo`） | `seckill/SeckillMqDemo.java` |
| 接入层 | HTTP 端点（`SeckillHttpServer`，含限流与 `/health`）；跨进程节点入口 `SeckillMultiProcessNode` | `seckill/` |
| 服务发现 | `ServiceRegistry`（注册/心跳/健康探测摘除/peer 同步/快照与 MySQL 持久化/SSE 推送）+ `RegistryWatcher`（订阅缓存+断线重连） | `seckill/ServiceRegistry.java` 等 |
| 网关 | `SeckillGateway`（轮询路由、失败重试、接口/活动/用户/IP/全局限流、共享令牌桶 `RedisTokenBucketRateLimiter`） | `seckill/SeckillGateway.java` |

## 真实验证过的能力（有可复查的本地实测输出）

| 能力 | 验证方式 | 结果摘要 |
| --- | --- | --- |
| MySQL 8.0 持久化 | `SeckillMysqlTest`（真实本机 MySQL 8.0.45） | 20 线程抢 5 件恰好 5 成功 15 售罄；重启一致；对账 0 差异 |
| Redis Lua 语义 | `RespStockStore` 真实 Redis 3.0.504 | 预扣/幂等/售罄/epoch/归还语义全通过 |
| RocketMQ 投递消费 | `SeckillMqDemo` 真实 RocketMQ 5.3.1 | `SEND_OK`、消费 1 条、重复确认幂等 false |
| 跨进程多实例 | `SeckillMultiProcessNode`（3 个独立 JVM） | 30 用户跨节点抢 15 件恰好 15 成功；同用户只 1 条预扣；对账 0 差异 |
| Redis 拓扑 | `RedisTopologyDemo` / `RedisFailoverDemo` | Sentinel 主节点发现；Cluster 同槽+`MOVED` 路由；杀主后自动提升、客户端重连续跑 |
| MySQL 主从 | `MysqlReplicationDemo` | 从库 IO/SQL 双 Yes、lag 0、主库写 15s 内复制 |
| 服务发现/网关 | `ServiceDiscoveryDemo`、`RegistryHaDemo`、`GatewayDemo`、`GatewayHaDemo` 等 | 健康摘除/恢复、peer 互同步、网关轮询路由与限流 429 |
| 压测 | `SeckillBenchmarkRunner`、`SeckillRealStackBenchmark`、`TopologyThroughputDemo` | 本地对照、真实 Redis 栈、单机 vs Cluster 吞吐 |

## 仍未完成（计划项 / 边界）

- 网关限流维度做成「任意业务 key 配置化」（当前为接口/活动/用户/IP/全局五类固定维度）。
- 多实例服务发现的高可用一致性（peer 同步是最终一致，非强一致；订阅缓存有严格比对开关 `setStrictConsistency`）。
- 生产级认证授权层（`X-Authenticated-User` 由本地 Demo 约定，未接真实登录/OAuth）。
- 网关限流窗口的内存治理仅对本地窗口做了 TTL/容量保护；生产应使用 Redis 共享桶。
- 分布式事务 / 跨服务一致性（当前为 Outbox + 对账，最终一致）。

## 状态定义

为避免文档之间口径漂移，统一使用四级状态（不再用一句「已完成」覆盖不同层次）：

| 状态 | 含义 |
| --- | --- |
| implemented | 代码已实现（可在仓库找到源码路径）。 |
| tested | 自动化或手动测试已执行并通过（示例/脚本可复跑）。 |
| verified | 有可复查的真实环境验证证据（真实 MySQL/Redis/RocketMQ/多进程实测输出）。 |
| planned | 尚未实现。 |

项目二当前状态：领域规则、持久化、接入层、服务发现、网关 = implemented + tested；
真实 MySQL、Redis、RocketMQ、跨进程、拓扑、主从 = verified（有实测输出，见上表）；网关限流任意 key 配置化、真实认证层 = planned。

## 实施设计需画的五条时序

正常、重复、超时、宕机、补偿五条时序，标数据所有者与事务边界（仍按原要求保留，见 `docs/03` 与各阶段文档）。
