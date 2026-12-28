# 代码入口

[ReservationDemo.java](ReservationDemo.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。

`java 09-projects/project-02-high-concurrency-order/code/ReservationDemo.java`

## 秒杀预扣切片（JDK 21，零第三方依赖，对应 docs/03 §3.3/§3.6/§5.4）

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 模型与端口 | [SeckillModels.java](seckill/SeckillModels.java) | 状态机枚举、返回语义 `ReserveCode`、`Reservation`/`Activity`/`Order`/`Flow`/`OutboxEvent`/`ReconcileEntry`、`StockStore` 端口、请求指纹 |
| 内存库存替身 | [InMemoryStockStore.java](seckill/InMemoryStockStore.java) | 与 §3.6 Lua 逐条对齐的返回码（幂等 2 / 不足 -1 / 未初始化 -2 / epoch 不符 -3 / 归还 1 或 0），用于默认门禁 |
| 真实 Redis 适配器 | [RespStockStore.java](seckill/RespStockStore.java) | JDK 原生 Socket 实现 RESP，`EVAL` 执行 §3.6 预扣/归还 Lua；默认跑离线编解码校验，连接真实 Redis 时验证 Lua |
| 本地事务存储 | [SeckillStore.java](seckill/SeckillStore.java) | 活动/预扣/订单/库存流水/Outbox/对账记录，模拟 §3.5 唯一键约束，Append-Only WAL 重放 |
| 持久化端口 | [SeckillStorePort.java](seckill/SeckillStorePort.java) | 存储抽象接口；`SeckillStore`（WAL 替身）与 `MysqlSeckillStore`（真实 MySQL）共同实现 |
| MySQL 8.0 存储 | [MysqlSeckillStore.java](seckill/MysqlSeckillStore.java) + [seckill_schema.sql](seckill/seckill_schema.sql) | 7 张 InnoDB 表（`sk_activity` 含库存守恒 CHECK、`sk_reservation` 唯一键 `(activity_id,user_id)`、`sk_orders`、`sk_flow`、`sk_outbox`、`sk_reconcile`、`sk_audit`）；条件更新 + 事务 + `FOR UPDATE SKIP LOCKED` Outbox 领取 + 1213/1205 重试 |
| 预扣服务 | [SeckillService.java](seckill/SeckillService.java) | 意图优先主链路（INIT → Redis Lua → RESERVED → DB 锁定 → Outbox）、崩溃恢复扫描、二次确认对账、支付/取消 |
| 切片验收 | [SeckillSliceTest.java](seckill/SeckillSliceTest.java) | 正常/重复/冲突/售罄/活动关闭、`AFTER_INIT`/`AFTER_REDIS`/`AFTER_LOCK` 恢复、receipt 丢失→RECONCILING、二次确认对账、旧 epoch 拒绝、30 并发不超卖、Outbox 租约 |
| MySQL 验收 | [SeckillMysqlTest.java](seckill/SeckillMysqlTest.java) | 真实 MySQL 8.0：预扣/重复/冲突/售罄、支付/取消、**20 线程抢 5 件恰好 5 成功 15 售罄**、重启新连接状态一致、Outbox、对账 0 差异 |
| 跨进程节点 | [SeckillMultiProcessNode.java](seckill/SeckillMultiProcessNode.java) | 3 个独立 JVM 共享 MySQL(sk)+Redis：30 用户跨节点抢 15 件恰好 15 成功 15 售罄；同用户跨节点只产生 1 条预扣；对账 0 差异（需显式 `--port/--join`，门禁默认离线自检） |
| Redis 拓扑验证 | [RedisTopologyDemo.java](seckill/RedisTopologyDemo.java) | Sentinel 主节点发现 + Cluster `cluster_state:ok`/同槽位/MOVED 重定向路由 + EVAL 语义（需 `--sentinel=` 或 `--cluster=`） |
| MySQL 复制验证 | [MysqlReplicationDemo.java](seckill/MysqlReplicationDemo.java) | 从库 `Replica_IO/SQL_Running=Yes`、主库写入 15s 内复制到从库（需 `--master= --replica=`） |
| Sentinel 客户端 | [SentinelStockStore.java](seckill/SentinelStockStore.java) | 通过 `SENTINEL get-master-addr-by-name` 解析主节点；命令失败（断连/READONLY）时重新解析并重连（最多 3 次） |
| 故障切换演练 | [RedisFailoverDemo.java](seckill/RedisFailoverDemo.java) | 进程内起主(6380)/从(6381)/3 Sentinel(26380-2) → 预扣 → 杀主 → Sentinel 提升新主 → 客户端重连 → 新主预扣成功且 receipt 已复制 |
| 服务注册中心 | [ServiceRegistry.java](seckill/ServiceRegistry.java) | `POST /registry/register`、`/heartbeat`、`/deregister`、`GET /registry/nodes`（只返回健康节点）；后台定时 `GET /health` 探测，连续失败摘除、恢复自动回 UP |
| 服务发现验证 | [ServiceDiscoveryDemo.java](seckill/ServiceDiscoveryDemo.java) | 2 节点注册 → 杀 A → 自动摘除只剩 B → 只打健康节点 10/10 成功 → A 重启恢复 2 节点 → B 主动下线 |
| Cluster 客户端 | [ClusterStockStore.java](seckill/ClusterStockStore.java) | 按 hash tag 槽位路由 + MOVED 重定向 + CRC16 槽位计算（与真实 `CLUSTER KEYSLOT` 一致，实测 8000） |
| 拓扑吞吐压测 | [TopologyThroughputDemo.java](seckill/TopologyThroughputDemo.java) | 单机 Redis vs Redis Cluster 同负载对照（req/s、created/s、P50/P95/P99） |
| 注册中心高可用 | [RegistryHaDemo.java](seckill/RegistryHaDemo.java) | 2 个 ServiceRegistry 互设 peers 双向同步（带 `X-Registry-Sync` 头防环路）；R1 关闭后从 R2 仍可发现并请求 4/4 成功；下线同步传播 |
| 秒杀网关 | [SeckillGateway.java](seckill/SeckillGateway.java) | 统一入口 + 从 ServiceRegistry 轮询健康节点 + 后端失败换节点重试 + 网关闭环限流 429 + `/gateway/stats` |
| 网关集成验证 | [GatewayDemo.java](seckill/GatewayDemo.java) | 轮询路由 A3/B3 → 杀 A 后全走 B → 限流 3/秒 时 3 成功 5 个 429 |
| 网关高可用 + 快照 | [GatewayHaDemo.java](seckill/GatewayHaDemo.java) | 2 个无状态网关实例都转发（gw1/gw2 各 A2/B2）；GW1 关闭后 GW2 仍 4/4 成功；注册中心快照文件在重启后恢复 A/B 节点 |
| 共享限流器 | [RateLimiter.java](seckill/RateLimiter.java) / [RedisTokenBucketRateLimiter.java](seckill/RedisTokenBucketRateLimiter.java) | Redis 令牌桶 Lua（跨网关实例共享）：`capacity=limit` 每秒补 `limit` 令牌；Redis 不可达时降级放行 |
| 共享限流验证 | [GatewaySharedRateLimitDemo.java](seckill/GatewaySharedRateLimitDemo.java) | 2 网关共用一个桶 key，limit=5/秒：跨两网关 12 请求 → 全局恰好 5 放行 7 个 429；1.2s 后令牌补充恢复放行 |
| 节点存储抽象 | [RegistryNodeStore.java](seckill/RegistryNodeStore.java) / [FileRegistryNodeStore.java](seckill/FileRegistryNodeStore.java) / [MysqlRegistryNodeStore.java](seckill/MysqlRegistryNodeStore.java) | 注册中心节点持久化：本地快照文件（默认）或 MySQL `registry_node` 表 |
| MySQL 持久化验证 | [RegistryMysqlPersistDemo.java](seckill/RegistryMysqlPersistDemo.java) | 注册 A/B → MySQL 表落库 → 下线 A 同步删除 → 重建注册中心从 MySQL 恢复 B |
| 按用户限流 | [GatewayPerUserRateLimitDemo.java](seckill/GatewayPerUserRateLimitDemo.java) | 每用户独立令牌桶：用户 A 4 次 → 2 通过 2 拒绝；用户 B 同期 4 次 → 2 通过 2 拒绝（互不影响）；1.2s 后 A 恢复 |
| 变更推送 | [RegistryWatchDemo.java](seckill/RegistryWatchDemo.java) | `GET /registry/watch` SSE：首帧 SNAPSHOT → 注册推 REGISTER → 摘除推 HEALTH（nodes 不含 A）→ 下线推 DEREGISTER，全程不轮询 |
| 订阅客户端 | [RegistryWatcher.java](seckill/RegistryWatcher.java) | 网关侧 SSE 订阅 + 本地节点缓存 + 断线自动重连（退避 100ms→2s，记录重连次数） |
| 订阅缓存/重连/IP 限流 | [GatewaySubscribeAndIpLimitDemo.java](seckill/GatewaySubscribeAndIpLimitDemo.java) | 网关凭订阅缓存路由；注册 C 经 SSE 进缓存（2→3）；注册中心关闭后 watcher 重连次数 +1；同 IP 4 次 2 通过 2 个 429，换 IP 放行 |
| 按接口限流 | [GatewayPerPathRateLimitDemo.java](seckill/GatewayPerPathRateLimitDemo.java) | `/seckill/reserve` 限 3/秒：8 次（不同用户+IP）→ 3 通过 5 拒绝；`?query` 与尾斜杠归一化后同桶（429）；1.2s 后恢复 |
| 按活动限流 + 严格一致性 | [GatewayActivityLimitAndConsistencyDemo.java](seckill/GatewayActivityLimitAndConsistencyDemo.java) | 活动 500 限 2/秒 → 4 次 2 通过 2 拒绝，活动 501 同期 4 次全通过；严格一致性开：缓存过期(2) vs 注册中心(1) 时以注册中心为准并计入 `cacheMismatches` |
| 安全边界 + 窗口清理 | [GatewaySecurityBoundaryDemo.java](seckill/GatewaySecurityBoundaryDemo.java) | 开启强制认证后无 `X-Authenticated-User` → 401；伪造 `X-Forwarded-For` 不换桶（仅在可信代理内才解析）；本地限流窗口 TTL 清理（2000 条 → 1 条） |
| 取消恢复 + 同事务 Outbox | [CancelOutboxConsistencyDemo.java](seckill/CancelOutboxConsistencyDemo.java) | Redis 归还失败 → `releaseState=REDIS_RELEASE_PENDING`；`recover()` 补归还（3→5，幂等）；支付/取消与事件同事务 |
| 限流短路 + Redis 故障策略 | [GatewayDimensionShortCircuitDemo.java](seckill/GatewayDimensionShortCircuitDemo.java) | 接口维度拒绝后不再消耗下游桶；Redis 不可用时 ALLOW/DENY/FALLBACK_LOCAL（默认 DENY） |
| HTTP 端点 | [SeckillHttpServer.java](seckill/SeckillHttpServer.java) | `POST /seckill/reserve`、`GET /seckill/result/{no}`、订单 pay/cancel、`/internal/reconcile/{id}`、`/internal/rebuild/{id}`；返回语义按 §4.3；含每用户限流 429；内建 20 线程端到端 |
| 重建协议测试 | [SeckillRebuildTest.java](seckill/SeckillRebuildTest.java) | §10.5 八步：epoch+1 fencing、REBUILDING 拒绝写入、旧 epoch Lua 返回 -3、负可售停重建转人工、在途未收敛不重建、重建后不丢不重、失败用新 epoch 重试 |
| 对照压测入口 | [SeckillBenchmarkRunner.java](seckill/SeckillBenchmarkRunner.java) | 无参烟雾；`--bench` 两组对照（充足库存 vs 高竞争）输出总请求速率/有效成单速率/分位与对账结果 |
| 真实 RocketMQ 集成 | [SeckillMqDemo.java](seckill/SeckillMqDemo.java) | Outbox claim → 真实 RocketMQ 发送 → 新订阅消费 → 幂等确认；每次使用唯一 topic 避免历史消息干扰；NameServer 不可达时输出 SKIP + 离线模型校验 |

真实 Redis 冒烟（可选，不纳入默认门禁）：

```powershell
$d='.session_tmps\seckillbuild'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -d $d 09-projects/project-02-high-concurrency-order/code/seckill/*.java
java -cp $d seckill.RespStockStore 127.0.0.1 6379
Remove-Item -Recurse -Force $d
```

统一门禁：`python -B scripts/run_examples.py`（默认走内存库存替身，离线可复现）。

## 真实 RocketMQ 集成

前置：本机 RocketMQ 5.3.1 NameServer(`9876`) + Broker(`10911`) 已启动（可用本地 m2 的 `rocketmq-broker`/`rocketmq-namesrv` jar 起进程）。示例每次使用唯一 topic，先发送（触发自动建 topic）再订阅消费。

依赖：`rocketmq-client 5.3.1` 及本地 m2 中的客户端依赖 jar（`scripts/examples.json` 的 `jars` 字段登记）；NameServer 不可达时输出 `SKIP` + 离线模型校验，不伪造 MQ 结果。

```powershell
# 需先启动 NameServer(9876) 与 Broker(10911)
$d='.session_tmps\mqbuild'; New-Item -ItemType Directory -Force $d | Out-Null
# classpath 见 scripts/examples.json 中 SeckillMqDemo 的 jars 字段
javac --release 21 -encoding UTF-8 -cp <jars> -d $d 09-projects/project-02-high-concurrency-order/code/seckill/*.java
java -cp "$d;<jars>" seckill.SeckillMqDemo
Remove-Item -Recurse -Force $d
```

实测：在本地 RocketMQ 5.3.1（NameServer 9876 / Broker 10911）上 `SEND_OK`、消费 1 条、重复确认返回 false（幂等）。

## 真实 Redis 栈压测（`SeckillRealStackBenchmark`）

库存走真实 Redis（`RespStockStore` 的 RESP + Lua，本机 6379），持久化仍为 `SeckillStore` 本地事务替身（**未接真实 MySQL**）。Redis 不可达时输出 `SKIP` + 离线校验。

```powershell
$d='.session_tmps\redisbuild'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -d $d `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillModels.java `
  09-projects/project-02-high-concurrency-order/code/seckill/InMemoryStockStore.java `
  09-projects/project-02-high-concurrency-order/code/seckill/RespStockStore.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillStore.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillService.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillHttpServer.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillRealStackBenchmark.java
java -cp $d seckill.SeckillRealStackBenchmark           # 探活
java -cp $d seckill.SeckillRealStackBenchmark --bench   # 两组对照实测
Remove-Item -Recurse -Force $d
```

实测（Windows 11 / 16 CPU / JDK 21.0.12.1 / 本机 Redis 3.0.504，8 并发 100 请求）：

| 场景 | 库存 | QUEUING | SOLD_OUT | 耗时 | 总请求速率 | 有效成单速率 | P50 | P95 | P99 | 对账 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `real-enough-stock` | 500 | 100 | 0 | 47ms | 2127.7/s | 2127.7/s | 2.85ms | 10.68ms | 11.65ms | PASS |
| `real-hot-contention` | 20 | 20 | 80 | 35ms | 2857.1/s | 571.4/s | 2.43ms | 4.88ms | 5.94ms | PASS |

说明：这是真实 Redis Lua 网络往返下的实测，不是 MySQL/集群压测；DB 持久化仍是本地替身，不宣称生产 QPS。

## 当前边界

## 真实 MySQL 8.0 持久化（`MysqlSeckillStore` + `SeckillMysqlTest`）

依赖 `mysql-connector-j 8.3.0`（本地 m2）；连接参数 `KB_DB_URL`/`KB_DB_USER`/`KB_DB_PASSWORD`（**无硬编码口令**），默认库 `sk`。首次运行读取 `seckill_schema.sql` 建表；不可达时输出 `SKIP` + 离线 schema 校验。

```powershell
$env:KB_DB_PASSWORD = '<你的本机口令>'
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS sk DEFAULT CHARACTER SET utf8mb4"
$jar="$env:USERPROFILE\.m2\repository\com\mysql\mysql-connector-j\8.3.0\mysql-connector-j-8.3.0.jar"
$d='.session_tmps\skbuild'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -cp $jar -d $d `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillModels.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillStorePort.java `
  09-projects/project-02-high-concurrency-order/code/seckill/InMemoryStockStore.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillStore.java `
  09-projects/project-02-high-concurrency-order/code/seckill/MysqlSeckillStore.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillService.java `
  09-projects/project-02-high-concurrency-order/code/seckill/SeckillMysqlTest.java
java -cp "$d;$jar" seckill.SeckillMysqlTest
Remove-Item -Recurse -Force $d
```

实测（本机 MySQL 8.0.45）：预扣/重复/冲突/售罄、支付/取消、**20 线程抢 5 件恰好 5 成功 15 售罄**、重启新连接状态一致、Outbox 领取/确认、对账 0 差异。`SeckillStorePort` 是存储抽象，`SeckillStore`（WAL 替身）与 `MysqlSeckillStore` 共用同一 `SeckillService`。

## 跨进程多实例（`SeckillMultiProcessNode`）

3 个独立 JVM 各自跑 HTTP 端点（18091/18092/18093），共享同一 MySQL `sk` 与同一 Redis：

```powershell
$env:KB_DB_PASSWORD = '<你的本机口令>'
$jar="$env:USERPROFILE\.m2\repository\com\mysql\mysql-connector-j\8.3.0\mysql-connector-j-8.3.0.jar"
$d='.session_tmps\skmp'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -cp $jar -d $d 09-projects/project-02-high-concurrency-order/code/seckill/{SeckillModels,SeckillStorePort,InMemoryStockStore,RespStockStore,SeckillStore,MysqlSeckillStore,SeckillService,SeckillHttpServer,SeckillMultiProcessNode}.java
$cp="$d;$jar"
Start-Process java -ArgumentList @('-cp',$cp,'seckill.SeckillMultiProcessNode','--port=18091','--node=P1','--activity=304','--stock=15','--seed=true') -WindowStyle Hidden
Start-Process java -ArgumentList @('-cp',$cp,'seckill.SeckillMultiProcessNode','--port=18092','--node=P2','--activity=304','--seed=false') -WindowStyle Hidden
Start-Process java -ArgumentList @('-cp',$cp,'seckill.SeckillMultiProcessNode','--port=18093','--node=P3','--activity=304','--seed=false') -WindowStyle Hidden
java -cp $cp seckill.SeckillMultiProcessNode --port=0 --join=http://127.0.0.1:18091,http://127.0.0.1:18092,http://127.0.0.1:18093 --activity=304 --stock=15
```

实测：`MP-FLASH nodes=3 users=30 queuing=15 soldOut=15`；`MP-SAME-USER codes=[QUEUING, QUEUING, QUEUING] reservationNos=[同一 rsv]`；`MP-RECONCILE {"diffs":0,"fixed":0,"manual":0,"boundary":true}`。

跨进程并发暴露并修复的两个真实缺陷：
1. `findOrInitReservation` 先 SELECT 再 INSERT → 并发同用户会撞唯一键；改为 **`INSERT IGNORE` + 回读判定**。
2. `lockInDb` 在 REPEATABLE READ 下普通读快照导致并发撞 `sk_orders` 唯一键；改为 **`sk_flow` 唯一键 `INSERT IGNORE` 原子占位**，占位失败方回读已建订单幂等返回。

## 拓扑验证（Redis Cluster / Sentinel / MySQL 主从）

Redis 键统一使用 `{activityId}` hash tag，使同一活动的 `stock` / `epoch` / `receipt` / `release` 键落同一 slot（Cluster 下 EVAL 原子执行的前提）。

```powershell
# Redis 拓扑（需先起 Cluster 7001-7003 或 Sentinel 26380）
java -cp $d seckill.RedisTopologyDemo --sentinel=127.0.0.1:26380 --master=mymaster
java -cp $d seckill.RedisTopologyDemo --cluster=127.0.0.1:7001,127.0.0.1:7002,127.0.0.1:7003
# MySQL 主从（需先起从库 3307 并配置复制）
java -cp "$d;$jar" seckill.MysqlReplicationDemo --master=127.0.0.1:3306 --replica=127.0.0.1:3307
```

实测：
- **Sentinel**：`SENTINEL get-master-addr-by-name mymaster` → 127.0.0.1:6380 → 连主执行 EVAL，预扣/幂等/售罄/epoch/归还语义全部通过。
- **Cluster**：`cluster_state:ok`、同活动键同槽（`CLUSTER KEYSLOT` 一致）、**MOVED 重定向路由**后 EVAL 成功。
- **MySQL 主从**：`Replica_IO_Running=Yes` / `Replica_SQL_Running=Yes`、`lag=0`，主库写入 `repl_demo.repl_probe` → 15s 内从库读到同一 token。

## 故障切换与健康检查

- `SentinelStockStore`：Sentinel 发现主节点 + 断连/READONLY 时重新解析并重连（最多 3 次）。
- `RedisFailoverDemo`：实测「主 6380 → 杀主 → Sentinel 提升 6381 → 客户端重连 → 新主预扣成功、receipt 已复制」。
- `SeckillHttpServer` 新增 `GET /health`：DB + Redis 读探活，都可用返回 `200 {"status":"UP","db":true,"redis":true}`，任一不可用 `503 {"status":"DOWN",...}`（供负载均衡/服务发现摘除）。

## 服务发现与拓扑吞吐

- `ServiceRegistry` + `ServiceDiscoveryDemo`：实测「注册 2 节点 → 杀 A → 健康检查连续失败摘除 → 只路由健康节点 10/10 成功 → A 重启恢复 → B 主动下线」。
- `ClusterStockStore`：hash tag 槽位路由 + MOVED 重定向；CRC16 与真实 `CLUSTER KEYSLOT` 一致（`seckill:{42}:stock` → 8000）。
- `TopologyThroughputDemo`（8 并发 200 请求，同负载）：

```powershell
java -cp $d seckill.TopologyThroughputDemo --bench                                        # 单机
java -cp $d seckill.TopologyThroughputDemo --cluster=127.0.0.1:7001,127.0.0.1:7002,127.0.0.1:7003
```

| 拓扑 | ok | 其他 | 耗时 | req/s | P50 | P95 | P99 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| standalone (6379) | 200 | 0 | 60ms | 3333.3 | 1.62ms | 3.22ms | 17.45ms |
| cluster (7001-7003) | 200 | 0 | 72ms | 2777.8 | 2.04ms | 4.39ms | 18.95ms |

## 注册中心高可用与网关

```powershell
java -cp $d seckill.RegistryHaDemo   # 注册中心双向同步 + R1 停机仍可发现
java -cp $d seckill.GatewayDemo      # 网关路由/摘除/限流
```

实测：
- `RegistryHaDemo`：`SYNC A via R1 -> R2 ok`、`SYNC B via R2 -> R1 ok`、`HA after R1 down: healthy=2 requests ok=4/4`、`AFTER-DEREGISTER nodes(R2)=[A]`（`/registry/all` 两侧视图一致，无同步环路）
- `GatewayDemo`：`GW-ROUTE stats={"routed":{"A":3,"B":3}}` → 杀 A 后 `{"routed":{"A":3,"B":7}}` → 限流 `ok=3 limited=5`

## 网关高可用与注册中心快照

- `ServiceRegistry.setSnapshotFile(path)`：节点注册/下线写快照文件，构造时自动加载（注册中心重启不丢服务列表，避免全量服务发现空窗）。
- 多网关实例：网关无状态（限流窗口在实例本地，计数按实例独立），客户端在多个网关间轮询；单网关挂掉不影响。
- `GatewayHaDemo` 实测：`GW-HA gw1={"routed":{"A":2,"B":2}} gw2={"routed":{"A":2,"B":2}}` → `GW1 down: gw2 4/4 ok` → `REGISTRY-SNAPSHOT restored nodes=[A, B]`。

## 共享限流与注册中心 MySQL 持久化

- `RedisTokenBucketRateLimiter`：Lua 令牌桶（`HMGET tokens/ts` → 按 `elapsed*limit/1000` 补充，上限 `limit`），**所有网关实例共享同一 bucket key → 全局 QPS 上限与实例数无关**（本地窗口限流是「每实例 limit/秒」）。
- `SeckillGateway` 构造可注入 `RateLimiter`（默认本地窗口，注入 Redis 令牌桶则跨实例共享）。
- 实测（`GatewaySharedRateLimitDemo`）：2 网关共用桶 key、limit=5/秒 → 跨两网关 12 请求 **全局 5 放行 7 个 429**；1.2s 后令牌补充恢复放行。

```powershell
java -cp $d seckill.GatewaySharedRateLimitDemo
java -cp "$d;$jar" seckill.RegistryMysqlPersistDemo
```

- `RegistryNodeStore` 抽象 + `FileRegistryNodeStore`（快照文件）/ `MysqlRegistryNodeStore`（`registry_node` 表）；`ServiceRegistry.setNodeStore(...)` 注入。
- 实测（`RegistryMysqlPersistDemo`）：`DB-AFTER-REGISTER nodes=2` → 下线 A `DB-AFTER-DEREGISTER nodes=1` → 重建注册中心 `RESTORED-FROM-MYSQL nodes=1`。

## 按用户限流与注册中心变更推送

- `RateLimiter` 增加 `allow(String key)` 维度方法：`RedisTokenBucketRateLimiter` 用 `key:userId` 作为独立桶（每用户一个桶），`SeckillGateway` 从请求体解析 `userId` 先按用户桶限流、再全局限流兜底。
- `GatewayPerUserRateLimitDemo`（真实 Redis 6379，2/秒/用户）：`PER-USER A: ok=2 limited=2 | B: ok=2 limited=2`（互不影响）→ 1.2s 后 A 恢复放行。
- `ServiceRegistry` 增加 SSE 订阅：`GET /registry/watch` 首帧推 SNAPSHOT（当前健康节点），之后每次变更推事件（`REGISTER` / `DEREGISTER` / `HEALTH`，携带最新健康节点 `nodes`）。⚠️ `HEALTH` 事件的 `id` 是发生变更的节点（被摘除的 A 仍出现在 `id`），要看 `nodes` 数组才知当前健康集合。
- `RegistryWatchDemo`：全程不轮询 `/registry/nodes`，依次收到 `SNAPSHOT` → 2 个 `REGISTER` → `HEALTH`（nodes 已不含 A）→ `DEREGISTER`。

## 网关订阅缓存、断线重连与按 IP 限流

- `RegistryWatcher`：订阅 `GET /registry/watch`，解析事件 `nodes` 整体替换本地缓存；断线自动重连（100ms 起退避，上限 2s）。
- `SeckillGateway.setWatcher(watcher)`：网关优先读订阅缓存（缓存未就绪时回退 `registry.healthyNodes()`）。
- `SeckillGateway.setRateLimitPerIp(n)`：按 IP 维度限流（`X-Forwarded-For` 优先，否则 remote address；`allow("ip:"+ip, n)` 各自阈值）；≤0 表示关闭，保持旧行为。
- 实测（`GatewaySubscribeAndIpLimitDemo`）：`WATCHER snapshot nodes=2` → 网关凭缓存路由 200 → 注册 C 后缓存 3 → 注册中心关闭后重连次数 +1 → `IP-LIMIT 10.0.0.1 ok=2 limited=2 | 10.0.0.2 allowed`。

## 按接口维度限流

- `SeckillGateway.setRateLimitPerPath(n)`（全接口默认）+ `setPathLimit(path, n)`（单接口阈值）。
- 路径归一化：去 query 与尾斜杠（`/seckill/reserve?x=1`、`/seckill/reserve/` 与 `/seckill/reserve` 同桶），防绕过。
- 限流顺序：按接口维度 → 按用户维度 → 按 IP 维度 → 全局限流兜底；`RateLimiter.allow(key, limit)` 支持每维度独立阈值（Redis 令牌桶按该阈值建桶，跨实例共享）。
- 实测（`GatewayPerPathRateLimitDemo`）：`PATH-LIMIT /seckill/reserve ok=3 limited=5` → `PATH-NORMALIZE query/slash same bucket -> 429` → `PATH-REPLENISHED after 1.2s ok=3`。

## 按活动限流与缓存严格一致性

- `SeckillGateway.setRateLimitPerActivity(n)`（全活动默认）+ `setActivityLimit(activityId, n)`（单活动阈值）；限流顺序：接口 → 活动 → 用户 → IP → 全局。
- `setStrictConsistency(true)`：路由前比对订阅缓存与注册中心健康列表，不一致以注册中心为准并计入 `cacheMismatches`（`/gateway/stats` 可见）。
- 实测（`GatewayActivityLimitAndConsistencyDemo`）：`ACTIVITY-LIMIT 500 -> ok=2 limited=2 | 501 ok=4`；`CONSISTENCY strict=off cacheMismatches=0` → `strict=on cacheMismatches=3`。
- ⚠️ `RegistryWatcher.close()` 不调 `HttpURLConnection.disconnect()`/`InputStream.close()`（chunked 流上会阻塞到服务端结束响应，实测把 1.8s 的用例拖到 31s 超时）→ 改为短读超时（500ms）循环 + `running` 标志，退出耗时 < 0.5s。

## 跨系统释放与同事务 Outbox（P0 修复）

- **取消后 Redis 归属**：`Order.releaseState` 状态机 `NONE → DB_RELEASE_COMMITTED → REDIS_RELEASE_PENDING → REDIS_RELEASED`。
  DB 取消 + 取消事件 Outbox 同事务提交；Redis 归还失败停在 `REDIS_RELEASE_PENDING`，`recover()` 按稳定 release id（`releaseReceiptKey(activityId, orderNo)`）幂等重试，`reconcile()` 登记 `REDIS_RELEASE_PENDING` 差异并两轮确认后重试；**不凭 DB 流水判定 Redis 已归还**。
- **支付/取消与 Outbox 同事务**：`payWithEvent` / `cancelWithEvent` 在同一本地事务写状态、库存、流水与 Outbox 事件，消除「状态已提交、事件缺失」双写窗口。
- **限流短路**：`handleReserve` 按 接口 → 活动 → 用户 → IP → 全局 顺序判断，前序维度拒绝后不再消耗后续桶。
- **Redis 限流故障策略**：`RedisTokenBucketRateLimiter.setFailurePolicy(ALLOW|DENY|FALLBACK_LOCAL)`，默认 `DENY`（fail-closed）；降级次数可观测。

## 安全边界（生产化前需注意）

- **用户身份**：优先取 `X-Authenticated-User`（由认证层注入）；请求体 `userId` 仅在未开启 `setRequireAuthenticatedUser(true)` 时兜底，客户端可控、可换 id 绕过按用户限流。开启后缺认证头返回 401。
- **客户端 IP**：`X-Forwarded-For` 只在远端地址命中 `setTrustedProxies(...)` 时才解析（按代理链从右往左取第一个非代理地址）；默认不信任任何转发头，直接用 remote address。
- **本地限流器**：`userWindows` 只适合教学/单机——带 TTL 清理（60s）与容量上限（50_000，超出降级放行）；跨实例全局一致请用 `RedisTokenBucketRateLimiter`。
- 上述约束不代表本地 Demo 不可运行；它们在 `GatewaySecurityBoundaryDemo` 中有对应断言。

## 当前边界

已实现意图优先预扣协议、崩溃恢复矩阵、`receipt` 丢失转 `RECONCILING`、二次确认对账（A/B/C 分级）、旧 epoch 命令拒绝、Outbox claim/confirm、HTTP 端点（含限流与返回语义、`/health` 健康检查）、冻结收敛重建（epoch/fencing）、本地对照压测、**真实 RocketMQ Outbox 投递与消费**、**真实 Redis Lua 栈压测**、**真实 MySQL 8.0 持久化**、**跨进程多实例并发（3 JVM 共享 MySQL+Redis）**、**Redis Cluster/Sentinel 路由与 MySQL 主从复制验证**、**Sentinel 自动故障切换与客户端重连**、**服务注册中心与健康驱动摘除/恢复**、**单机 vs Cluster 吞吐对照**、**注册中心多实例高可用（peer 同步）**、**网关层集成（路由/重试/限流）**、**网关多实例高可用与注册中心快照持久化**、**网关跨实例共享限流（Redis 令牌桶）**、**注册中心 MySQL 持久化**、**网关按用户粒度限流**、**注册中心 SSE 变更推送**、**网关订阅缓存 + 断线重连**、**按 IP 维度限流**、**按接口维度限流（含路径归一化）**、**按活动 id 维度限流**、**订阅缓存与注册中心严格一致性校验**、**身份/IP 可信来源约束与本地窗口 TTL/容量保护**。**未实现**：限流桶按任意业务 key 配置化（当前为接口/活动/用户/IP/全局五类固定维度）、真实认证授权层（OAuth/登录）。
