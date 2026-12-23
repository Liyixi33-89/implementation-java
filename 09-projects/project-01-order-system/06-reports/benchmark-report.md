# 压测报告（本地 JDK 21 HTTP + WAL 实测）

状态：**已执行本地零依赖 HTTP 基准实测（非 MySQL/Redis/MQ 生产级压测）**。

## 1. 环境与边界

- **OS / 架构**：Windows 11 / `amd64`
- **CPU**：16 逻辑处理器
- **JDK**：21.0.12.1
- **被测组件**：`order.interfaces.OrderHttpServer`（JDK `HttpServer` + `ThreadPoolExecutor` 有界队列）+ `WalOrderStore`（Append-Only 本地磁盘 WAL，每次有效状态变更即时写盘，单机 `ReentrantLock` 串行提交）
- **压测客户端**：`order.app.OrderBenchmarkRunner --bench`（JDK `HttpClient`）
- **重要边界**：未连接 MySQL 8.0 / Redis / RocketMQ，无跨节点网络往返；结果仅用于观察单机实现下“有效成单 vs 库存拒绝 vs 幂等回放”的吞吐差异与尾延迟特征。

## 2. 预热与负载模型

- **预热**：独立 `warmup-sku` 串行发送 20 次正常下单请求（HTTP 201），避免首次 JIT 编译影响分位延迟。
- **对比三组负载（每组 300 次请求）**：
  1. `enough-stock-no-replay`：库存 500、8 并发线程、300 个唯一请求（全有效成单，均写 WAL）。
  2. `hot-contention-and-replay`：库存 100、12 并发线程、300 个唯一请求抢购 100 件（100 成单写 WAL + 200 库存不足 422 拒绝）。
  3. `idempotent-replay-mix`：库存 100、12 并发线程、40 个唯一幂等键共 300 次请求（40 成单 + 260 幂等回放）。

## 3. 实测结果（2026-12-23）

| 场景 | 并发 | 总请求 | 201 成单 | 200 回放 | 409 冲突 | 422 缺货 | 耗时(ms) | 总请求速率(req/s) | 有效成单速率(created/s) | P50(ms) | P95(ms) | P99(ms) | 对账 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `enough-stock-no-replay` | 8 | 300 | 300 | 0 | 0 | 0 | 567 | 529.1 | 529.1 | 14.27 | 20.39 | 24.11 | PASS |
| `hot-contention-and-replay` | 12 | 300 | 100 | 0 | 0 | 200 | 310 | 967.7 | 322.6 | 8.59 | 22.22 | 25.56 | PASS |
| `idempotent-replay-mix` | 12 | 300 | 40 | 260 | 0 | 0 | 210 | 1428.6 | 190.5 | 6.84 | 17.73 | 22.88 | PASS |

## 4. 关键观察（实测结论）

1. **总请求速率会掩盖真实下单吞吐**：第 2 组由于 200 次请求在进入 WAL 落盘前即被库存检查拒绝（HTTP 422），总请求速率达到 `967.7 req/s`，但真实 `created/s` 只有 `322.6`，比第 1 组（`529.1`）更低。
2. **回放走内存判重不写盘，拉低 P50**：第 3 组中 86.7% 为幂等回放（HTTP 200），耗时缩短到 210ms；但实际新创建订单吞吐仅 `190.5/s`。
3. **资源守恒与逐笔对账**：三组压测结束后均自动运行 `reconcile()`，确认订单、预扣明细、库存流水、`available + locked + sold == total` 及 Outbox 全部 0 差异。
