# 测试用例任务

当前已交付并通过的本地零依赖测试（由 `python -B scripts/run_examples.py` 统一编译执行）：

| 类别 | 覆盖场景 | 所在测试入口 |
| --- | --- | --- |
| 双日志恢复切片 | 正常/重放/冲突/缺货、`AFTER_INIT`/`AFTER_DISPATCHED`/`AFTER_RECEIPT` 恢复、截断/CRC 篡改/epoch 不符/缺失日志拒绝启动 | [LocalRecoverySliceTest.java](../code/reservation/LocalRecoverySliceTest.java) |
| 意图优先预扣 | 正常 `QUEUING`、重复 `ALREADY_JOINED`、同键异参 `REQUEST_CONFLICT`(409)、缺货 `SOLD_OUT`、活动关闭 `ACTIVITY_CLOSED` | [SeckillSliceTest.java](../code/seckill/SeckillSliceTest.java) |
| 崩溃恢复矩阵 | `AFTER_INIT`/`AFTER_REDIS`/`AFTER_LOCK` 三种注入恢复、receipt 丢失转 `RECONCILING`、二次确认对账（A/B/C 分级） | [SeckillSliceTest.java](../code/seckill/SeckillSliceTest.java) |
| 重建（epoch/fencing） | 冻结窗口拒写 503、旧 epoch Lua 返回 -3、负可售停重建、在途未收敛不重建、失败用新 epoch 重试 | [SeckillRebuildTest.java](../code/seckill/SeckillRebuildTest.java) |
| HTTP 端点 | `/seckill/reserve`、`/seckill/result/{no}`、订单 `pay`/`cancel`、`/internal/reconcile`、`/internal/rebuild`；401/400/200/409/429/503 语义 | [SeckillHttpServer.java](../code/seckill/SeckillHttpServer.java) |
| 真实 Redis 冒烟（可选） | RESP 编解码 + Lua 预扣/幂等/库存不足(-1)/epoch(-3)/未初始化(-2)/归还幂等（真实 Redis 3.0.504 实测通过） | [RespStockStore.java](../code/seckill/RespStockStore.java) |

**已覆盖（真实 MySQL 8.0.45，`SeckillMysqlTest`）**：预扣/重复/冲突/售罄、支付/取消、20 线程抢 5 件恰好 5 成功 15 售罄、重启新连接状态一致、Outbox 领取/确认、对账 0 差异；`MysqlSeckillStore` 条件更新 + 事务 + `FOR UPDATE SKIP LOCKED` + 1213/1205 重试。

**已覆盖（跨进程多实例，`SeckillMultiProcessNode`）**：3 个独立 JVM 共享 MySQL `sk` + Redis——30 用户跨节点抢 15 件恰好 15 成功 15 售罄；同用户跨节点只产生 1 条预扣（`QUEUING/ALREADY_JOINED` 语义）；并发后对账 0 差异。

**已覆盖（拓扑，`RedisTopologyDemo` + `MysqlReplicationDemo`）**：Sentinel 主节点发现（`SENTINEL get-master-addr-by-name` → 主节点执行 EVAL 语义通过）；Cluster（`cluster_state:ok`、同活动键同槽、MOVED 重定向路由、EVAL 语义）；MySQL 主从（`Replica_IO/SQL_Running=Yes`、`lag=0`、主库写入 15s 内复制到从库）。键改造为 `{activityId}` hash tag 以支持 Cluster 同槽 EVAL。

**已覆盖（故障切换与健康检查）**：`SentinelStockStore` 自动发现主节点 + 断连/READONLY 重连；`RedisFailoverDemo`（杀主 6380 → Sentinel 提升 6381 → 客户端重连 → 新主预扣成功、receipt 已复制）；`SeckillHttpServer` `GET /health`（DB+Redis 探活，UP 200 / DOWN 503）。

**已覆盖（服务发现与拓扑吞吐）**：`ServiceRegistry` + `ServiceDiscoveryDemo`（注册 2 节点 → 杀 A → 健康探活连续失败摘除 → 只路由健康节点 10/10 成功 → 重启恢复 → 主动下线）；`ClusterStockStore` 槽位 CRC16 与真实 `CLUSTER KEYSLOT` 一致（8000）；`TopologyThroughputDemo` 单机 3333 req/s（P50 1.62ms）vs Cluster 2778 req/s（P50 2.04ms）。

**已覆盖（注册中心高可用 + 网关）**：`RegistryHaDemo`（2 注册中心互设 peers 双向同步、R1 停机后从 R2 仍可发现并请求 4/4 成功、下线传播、`/registry/all` 两侧一致无环路）；`GatewayDemo`（网关轮询路由 A3/B3、杀 A 后全走 B、网关限流 3/秒 时 3 成功 5 个 429）。

**已覆盖（网关高可用 + 注册中心快照）**：`GatewayHaDemo`（2 个无状态网关实例都转发 A2/B2、GW1 关闭后 GW2 4/4 成功、注册中心快照文件重启后恢复 A/B 节点）。

**已覆盖（共享限流 + 注册中心 MySQL 持久化）**：`GatewaySharedRateLimitDemo`（2 网关共用一个 Redis 令牌桶 key，limit=5/秒 → 跨两网关 12 请求全局 5 放行 7 个 429，1.2s 后令牌补充恢复放行）；`RegistryMysqlPersistDemo`（注册 A/B 落 `registry_node` 表 → 下线 A 同步删除 → 重建注册中心从 MySQL 恢复 B）。

**已覆盖（按用户限流 + 变更推送）**：`GatewayPerUserRateLimitDemo`（每用户独立令牌桶，2/秒/用户：A 4 次 2 通过 2 拒绝、B 同期同样且互不影响、1.2s 后恢复）；`RegistryWatchDemo`（`GET /registry/watch` SSE 推送 SNAPSHOT/REGISTER/HEALTH/DEREGISTER，全程不轮询）。

**已覆盖（订阅缓存 + 重连 + 按 IP 限流）**：`GatewaySubscribeAndIpLimitDemo`（网关凭 SSE 订阅缓存路由、注册 C 推进入缓存 2→3、注册中心关闭后 watcher 重连 +1、同 IP 4 次 2 通过 2 个 429 而换 IP 放行）。

**已覆盖（按接口限流）**：`GatewayPerPathRateLimitDemo`（`/seckill/reserve` 限 3/秒：不同用户+IP 8 次 → 3 通过 5 拒绝；带 `?query` 与尾斜杠归一化后同桶 429；1.2s 后恢复）。

**已覆盖（按活动限流 + 缓存严格一致性）**：`GatewayActivityLimitAndConsistencyDemo`（活动 500 限 2/秒 → 4 次 2 通过 2 拒绝、活动 501 同期 4 次全通过；`setStrictConsistency(true)` 时缓存过期(2) vs 注册中心(1) 以注册中心为准并计入 `cacheMismatches`）。

**已覆盖（安全边界 + 本地窗口清理）**：`GatewaySecurityBoundaryDemo`（强制认证下无 `X-Authenticated-User` → 401；伪造 `X-Forwarded-For` 不换桶；可信代理才解析 XFF；本地限流窗口 TTL 清理 2000 条 → 1 条）。

**已覆盖（取消后 Redis 释放恢复 + 同事务 Outbox）**：`CancelOutboxConsistencyDemo`（Redis 归还失败 → releaseState=REDIS_RELEASE_PENDING、DB 流水已存在；recover() 补归还 available 3→5 且幂等；pay/cancel 与事件同事务、重复调用不重复写事件）。

**待复验（真实 MySQL + 真实 Redis 取消释放恢复，P02-002）**：`MysqlCancelReleaseRecoveryTest`（**测试代码 = implemented**；需 `KB_DB_PASSWORD` + 本机 MySQL 8.0 + Redis 6379）。
- 测试内容：MySQL 取消成功但 Redis 释放失败 → `REDIS_RELEASE_PENDING`；重启后 `recover()` 补归还；两个恢复者并发抢同一待恢复订单 → Redis 只 +1 件（release receipt 幂等）、`released` 计数只 1；最终订单/释放状态/库存流水/Redis 数量一致、对账 0 差异。
- **状态口径（不要当成已验证）**：
  - 取消后 Redis 释放恢复代码：implemented；
  - 该验收测试代码：implemented（本次本地真实环境执行通过，但证据未纳入 CI）；
  - 单线程恢复路径：待真实环境复验（CI 无 MySQL/Redis 时该测试 SKIP）；
  - 两个恢复者竞争同一待恢复记录：本轮已补有效覆盖（并发前独立准备 pending 订单 + 断言 `released == 1` 且 Redis 只 +1），待复验；
  - 完整验收：pending（`verified` 需要 CI 或固定环境可复跑的实测输出）。
- 该测试全程 `skipReset=true`（不清空 sk 库），使用唯一 activityId + 唯一用户避免干扰已有数据。

**已覆盖（多维限流短路 + Redis 故障策略）**：`GatewayDimensionShortCircuitDemo`（接口维度拒绝后不再消耗用户/IP 桶；Redis 不可用时 ALLOW/DENY/FALLBACK_LOCAL 三策略，默认 DENY fail-closed）。

**尚未覆盖**：限流桶按任意业务 key 配置化、真实认证授权层（planned）。
