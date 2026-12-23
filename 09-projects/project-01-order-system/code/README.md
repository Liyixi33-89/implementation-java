# 代码入口

保留入门规则入口 [OrderLifecycleDemo.java](OrderLifecycleDemo.java)，并新增纯 JDK 21 零第三方依赖的分层可运行工程：

| 模块 | 文件 | 职责与自测范围 |
| --- | --- | --- |
| Domain | [OrderDomain.java](order/domain/OrderDomain.java) | 库存守恒不变式、订单/预扣/幂等/Outbox 模型、请求指纹、存储端口 |
| Infrastructure | [WalOrderStore.java](order/infrastructure/WalOrderStore.java) | 单机本地事务锁、Append-Only WAL 磁盘重放恢复、租约反查回填、逐笔对账 |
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

## 当前边界

已实现真实本地 HTTP 端点、有界线程池、WAL 落盘与重启重放、幂等指纹与 Outbox 中继、多线程并发与故障注入；**尚未接入真实 MySQL 8.0 InnoDB、Redis 或 RocketMQ 跨进程部署**。
