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

## 当前边界

已实现意图优先预扣协议、崩溃恢复矩阵、`receipt` 丢失转 `RECONCILING`、二次确认对账（A/B/C 分级）、旧 epoch 命令拒绝、Outbox claim/confirm、HTTP 端点（含限流与返回语义）、冻结收敛重建（epoch/fencing）、本地对照压测、**真实 RocketMQ Outbox 投递与消费**、**真实 Redis Lua 栈压测**、**真实 MySQL 8.0 持久化**；**未实现**：Redis/MySQL 集群拓扑压测、跨进程多实例并发（项目二）、服务发现与健康检查。
