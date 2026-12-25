# 代码入口

保留入门规则入口 [OrderLifecycleDemo.java](OrderLifecycleDemo.java)，并新增纯 JDK 21 零第三方依赖的分层可运行工程：

| 模块 | 文件 | 职责与自测范围 |
| --- | --- | --- |
| Domain | [OrderDomain.java](order/domain/OrderDomain.java) | 库存守恒不变式、订单/预扣/幂等/Outbox 模型、请求指纹、存储端口 |
| Infrastructure | [WalOrderStore.java](order/infrastructure/WalOrderStore.java) | 单机本地事务锁、Append-Only WAL 磁盘重放恢复、租约反查回填、逐笔对账 |
| MySQL 8.0 适配器 | [MysqlOrderStore.java](order/infrastructure/MysqlOrderStore.java) | `OrderStorePort` 的 InnoDB 实现：单事务提交、条件更新（库存/状态）、幂等键唯一、Outbox 领取、对账；建表见 [schema.sql](order/infrastructure/schema.sql) |
| Application | [OrderApplication.java](order/application/OrderApplication.java) | 下单/查询/支付/取消用例、字段级校验、Outbox 中继与 `CyclicBarrier` 并发竞争 |
| Interfaces (HTTP) | [OrderHttpServer.java](order/interfaces/OrderHttpServer.java) | JDK `HttpServer` + 有界 `ThreadPoolExecutor`、`/api/orders` 等端点与 `HttpClient` E2E |
| Benchmark Runner | [OrderBenchmarkRunner.java](order/app/OrderBenchmarkRunner.java) | 预热 + 三组对照 HTTP 压测与对账校验 |

## 运行命令

1. 统一门禁检查（逐层编译运行全部模块烟雾与功能验证）：

```powershell
python -B scripts/run_examples.py
```

2. 独立运行本地 HTTP 基准压测（先编译到临时目录，运行后清理）：

```powershell
$d='.session_tmps\benchbin'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -d $d `
  09-projects/project-01-order-system/code/order/domain/OrderDomain.java `
  09-projects/project-01-order-system/code/order/infrastructure/WalOrderStore.java `
  09-projects/project-01-order-system/code/order/application/OrderApplication.java `
  09-projects/project-01-order-system/code/order/interfaces/OrderHttpServer.java `
  09-projects/project-01-order-system/code/order/app/OrderBenchmarkRunner.java
java -cp $d order.app.OrderBenchmarkRunner --bench
Remove-Item -Recurse -Force $d
```

## MySQL 8.0 实测

依赖：`mysql-connector-j 8.3.0`（本地 m2 已存在时由 `scripts/run_examples.py` 自动加入 classpath，不联网下载）。连接参数由环境变量或系统属性提供，**不含硬编码口令**：`KB_DB_URL`/`KB_DB_USER`/`KB_DB_PASSWORD`（或 `-Dkb.db.url/-Dkb.db.user/-Dkb.db.password`），URL 默认 `jdbc:mysql://127.0.0.1:3306/order_kb`；未提供口令时输出 `SKIP` + 离线 schema 校验。

```powershell
$env:KB_DB_PASSWORD = '<你的本机口令>'   # 不要写进仓库
$d='.session_tmps\mysqlbuild'; New-Item -ItemType Directory -Force $d | Out-Null
$jar="$env:USERPROFILE\.m2\repository\com\mysql\mysql-connector-j\8.3.0\mysql-connector-j-8.3.0.jar"
javac --release 21 -encoding UTF-8 -cp $jar -d $d `
  09-projects/project-01-order-system/code/order/domain/OrderDomain.java `
  09-projects/project-01-order-system/code/order/infrastructure/MysqlOrderStore.java
java -cp "$d;$jar" order.infrastructure.MysqlOrderStore
Remove-Item -Recurse -Force $d
```

首次运行会读取 [schema.sql](order/infrastructure/schema.sql) 建表；MySQL 不可达时输出 `SKIP` + 离线 schema 校验，不伪造数据库结果。

### MySQL 并发专项（`FOR UPDATE SKIP LOCKED` / 死锁重试 / 锁等待 / 多连接）

`MysqlOrderStoreConcurrencyTest`（登记在 `scripts/examples.json`，随全量门禁运行，需 `KB_DB_PASSWORD`）：

| 场景 | 断言 |
| --- | --- |
| `FOR UPDATE SKIP LOCKED` 多 worker 领取 | 4 个独立连接各领 8 条、共 30 条，**无重复、合计恰好 30 条**，无异常 |
| 多连接（模拟多实例）并发下单 | 30 连接抢 10 件：**恰好 10 成功 20 库存不足 0 其他**，库存守恒，对账 0 差异 |
| 锁等待 | 一个连接持行锁时，另一连接更新同一行触发 **1205 锁等待超时**（约 1s） |
| 并发支付/取消 | 同一订单**恰好 1 赢家 1 STATE_CONFLICT**，取消后库存守恒 |
| 死锁重试 | `withDeadlockRetry` 对 MySQL 1213/1205 最多重试 3 次（20/40/80ms 退避），超过才抛错 |

并发安全修复：`claimIdempotency` 由「先 SELECT 再 INSERT」改为 **`INSERT IGNORE` + 回读判定**，避免多个进程同时抢同一幂等键时撞主键（跨进程验证中暴露的真实缺陷）。

### 跨进程部署验证（`MultiProcessNode`）

3 个独立 JVM 进程各自监听 HTTP 端口（18081/18082/18083），共享同一 MySQL `order_kb`：

```powershell
$env:KB_DB_PASSWORD = '<你的本机口令>'
$jar="$env:USERPROFILE\.m2\repository\com\mysql\mysql-connector-j\8.3.0\mysql-connector-j-8.3.0.jar"
$d='.session_tmps\mpbuild'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -cp $jar -d $d `
  09-projects/project-01-order-system/code/order/domain/OrderDomain.java `
  09-projects/project-01-order-system/code/order/infrastructure/WalOrderStore.java `
  09-projects/project-01-order-system/code/order/infrastructure/MysqlOrderStore.java `
  09-projects/project-01-order-system/code/order/application/OrderApplication.java `
  09-projects/project-01-order-system/code/order/interfaces/OrderHttpServer.java `
  09-projects/project-01-order-system/code/order/app/MultiProcessNode.java
$cp="$d;$jar"
# 节点 1 建库存，节点 2/3 不清库（openShared()）
Start-Process java -ArgumentList @('-cp',$cp,'order.app.MultiProcessNode','--port=18081','--node=N1','--seed=true','--sku=sku-mp','--stock=10') -WindowStyle Hidden
Start-Process java -ArgumentList @('-cp',$cp,'order.app.MultiProcessNode','--port=18082','--node=N2','--seed=false','--sku=sku-mp') -WindowStyle Hidden
Start-Process java -ArgumentList @('-cp',$cp,'order.app.MultiProcessNode','--port=18083','--node=N3','--seed=false','--sku=sku-mp') -WindowStyle Hidden
# 跨进程并发同一幂等键（1 创建 + 其余 409 IN_PROGRESS），收敛后全部节点重放同一订单
java -cp $cp order.app.MultiProcessNode --port=0 --join=http://127.0.0.1:18081,http://127.0.0.1:18082,http://127.0.0.1:18083 --sku=sku-mp --seed=false
```

实测：`MP-JOIN created=1 replayed=0 inProgress409=2 orderNo=ORD-5`，收敛后三个节点重放同一 `orderNo`；共享 MySQL 中 3 个订单、`sku-mp` 库存守恒 `available+locked+sold=10`。门禁默认入口（无 `--port`）只做离线参数自检并输出 `SKIP`。

## 当前边界

已实现真实本地 HTTP 端点、有界线程池、WAL 落盘与重启重放、幂等指纹与 Outbox 中继、多线程并发与故障注入、**MySQL 8.0 InnoDB 真实适配器**（单事务 + 条件更新 + `SKIP LOCKED` 领取 + 死锁重试 + 锁等待 + 多连接/跨进程并发实测）；**未接入**：Redis 集成、RocketMQ 跨进程部署、多实例共享 MySQL 的集群级压测。
