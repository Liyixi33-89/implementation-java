# 压测报告（本地 JDK 21 HTTP + 内存 Redis 替身 + WAL 存储）

状态：**已执行本地对照实测（非 MySQL/Redis 集群/MQ 生产级压测）**，数据为 2026-12-24 一次真实运行结果。

## 1. 环境与边界

- **OS / 架构**：Windows 11 / `amd64`；**CPU**：16 逻辑处理器；**JDK**：21.0.12.1
- **被测路径**：`SeckillHttpServer`（JDK `HttpServer` + 有界 `ThreadPoolExecutor`）→ `SeckillService`（意图优先：短事务 A 落 INIT → 库存 Lua 语义 → 短事务 B 置 RESERVED → DB 锁定 → Outbox）→ `InMemoryStockStore`（与 docs/03 §3.6 Lua 语义对齐的内存替身）+ `SeckillStore`（本地锁 + Append-Only WAL 落盘）
- **压测客户端**：`SeckillBenchmarkRunner --bench`（JDK `HttpClient`，12 并发线程，300 请求/组）
- **未覆盖**：真实 Redis 网络往返、真实 MySQL InnoDB 行锁、真实 MQ 投递、跨进程并发；**不可用于对外宣称线上 QPS/P99**。

## 2. 负载模型

- **预热**：独立活动（activity=2，1000 库存）串行 20 次请求，避免连接建立与 JIT 影响分位，且不占用压测库存。
- **对照两组（同一服务实例参数：12 线程、300 请求）**：
  1. `enough-stock`：库存 1000，无拒绝 → 全部有效成单。
  2. `hot-contention`：库存 50，大量拒绝 → 观察“总请求速率”与“有效成单速率”差异。

## 3. 实测结果

| 场景 | 并发 | 请求 | 库存 | QUEUING(成功) | SOLD_OUT(售罄) | 其他 | 耗时(ms) | 总请求速率(req/s) | 有效成单速率(created/s) | P50(ms) | P95(ms) | P99(ms) | 对账 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `enough-stock` | 12 | 300 | 1000 | 300 | 0 | 0 | 1984 | 151.2 | 151.2 | 77.50 | 99.50 | 108.52 | PASS |
| `hot-contention` | 12 | 300 | 50 | 50 | 250 | 0 | 1086 | 276.2 | 46.0 | 36.85 | 76.89 | 92.86 | PASS |

状态分布：`enough-stock` → `activity1(waitPay=300, locked=300, sold=0)`；`hot-contention` → `activity1(waitPay=50, locked=50, sold=0)`。

## 4. 关键观察

1. **总请求速率会掩盖真实成单能力**：高竞争组总请求 `276.2 req/s` 高于充足库存组 `151.2 req/s`，但有效成单只有 `46.0/s`——因为 250 个被拒请求在进入 WAL 落盘前就返回 `SOLD_OUT`。只看 QPS 会把“拒绝得快”误判为“系统更强”。
2. **拒绝路径的延迟更低**：高竞争组 P50 `36.85ms` 低于充足库存组 `77.50ms`，同样是因为拒绝请求不写 WAL、不锁 DB。
3. **库存守恒与对账**：两组结束后自动 `reconcile(1, now)` 均 0 差异；`locked` 与成功数一致（300/50），`sold=0`（尚未支付），`available + locked + sold == total` 成立。

## 5. 复现方式

```powershell
$d='.session_tmps\seckillbuild'; New-Item -ItemType Directory -Force $d | Out-Null
javac --release 21 -encoding UTF-8 -d $d 09-projects/project-02-high-concurrency-order/code/seckill/*.java
java -cp $d seckill.SeckillBenchmarkRunner --bench
Remove-Item -Recurse -Force $d
```

## 6. 后续需要在真实环境补测的项

- 真实 Redis（单 key Lua 上限、网络 RTT）
- 真实 MySQL InnoDB（唯一约束竞争、行锁等待、`SELECT ... FOR UPDATE SKIP LOCKED` Outbox）
- 真实 MQ 与消费端幂等
- 跨进程多实例并发与 epoch fencing 下的重建
