---
title: 熔断、超时与隔离
id: dist-breaker
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["dist-limit", "concurrency-future"]
tags: ["Circuit Breaker", "Timeout", "Bulkhead"]
estimated_hours: 4
---

# 熔断、超时与隔离

## 1. 学习目标

说清熔断器三态（CLOSED/OPEN/HALF_OPEN）与状态迁移条件；理解超时必须小于上游预算并控制重试次数；会用舱壁隔离让一个慢下游不拖垮其他调用；知道降级（fallback）与快速失败的区别。

## 2. 前置知识

`dist-limit`：[容量、限流与背压](../rate-limiting/dist-limit.md)；`concurrency-future`：[Future 与 CompletableFuture](../../03-concurrency/completable-future/concurrency-future.md)。

## 3. 核心概念

- **熔断器三态**：`CLOSED`（正常）→ 失败率超阈值 → `OPEN`（快速失败）→ 等待窗口后 `HALF_OPEN`（受限试探）→ 成功回到 `CLOSED` / 失败重新 `OPEN`。
- **阈值**：最小调用次数 + 失败率（避免少量样本误熔断）。
- **超时**：每次调用必须有超时，且重试总时长 ≤ 上游分配预算。
- **舱壁隔离**：每个下游独立线程池/信号量；一个慢下游只耗尽自己的配额。
- **降级 fallback**：依赖失败时返回兜底值（缓存、默认值），保证主流程可用。
- **快速失败**：熔断 OPEN 时立即返回错误，不再排队等待。
- **重试**：只对幂等请求重试，次数有限 + 退避。
- **监控**：熔断状态变化、拒绝数、超时率要暴露到指标。

## 4. 底层原理

熔断器在调用前检查状态（`allow`），调用后记录结果（`record`）。失败率按滑动窗口统计（本示例用计数窗口）。`OPEN` 状态维持 `openForMs`，到期转 `HALF_OPEN` 放行少量（`halfOpenMaxCalls`）试探请求；试探成功数达标则恢复 `CLOSED`，任一失败重新 `OPEN` 并刷新计时。超时用 deadline/budget 判断，舱壁用信号量计数在飞请求数。

**并发保护（DIST-006）**：`allow()` / `record()` 是 `synchronized` 的——状态迁移与试探许可必须原子，否则多线程同时进入 `HALF_OPEN` 时会放行超过 `halfOpenMaxCalls` 的试探（示例 10 有 16 线程竞态断言，只放行 2 个）。真实实现还要用原子状态迁移（`AtomicReference`+CAS）或受控许可（Semaphore）替代粗锁，并避免在锁内执行下游调用。**本 Demo 是单进程规则模拟**：跨实例熔断状态需集中化（否则每个实例各自熔断）。

## 5. 执行流程

调用前 `allow()`：CLOSED 放行 / OPEN 快速失败 / HALF_OPEN 限量放行 → 执行（带超时）→ `record(success/failure)` → 状态迁移 → 告警/指标。

## 6. 代码示例

[CircuitBreakerDemo.java](../examples/CircuitBreakerDemo.java)：正常 CLOSED、窗口未满不熔断、失败率 60% 熔断 OPEN、OPEN 期间快速失败并计数拒绝、等待期未满仍拒、到期转 HALF_OPEN 且试探有上限、试探成功恢复 CLOSED、试探失败重新 OPEN 并刷新计时、超时判断、舱壁隔离与释放。

```powershell
java 07-distributed-system/examples/CircuitBreakerDemo.java
```

期望 `PASS CircuitBreakerDemo`。

## 7. 实战练习

1. 5 次窗口 3 次失败 → 熔断；窗口未满 5 次不熔断；
2. OPEN 期间 `allow` 立即返回 false 并记录拒绝；
3. 等待期满转 HALF_OPEN，只放一个试探请求；
4. HALF_OPEN 成功 → CLOSED；失败 → 重新 OPEN 且等待时间刷新；
5. 下游 500ms 超过 300ms 预算 → 超时；舱壁 2 槽位满后第三个被拒但其他下游不受影响；
6. 16 线程同时 `allow()` 进入 `HALF_OPEN`（`halfOpenMaxCalls=2`）→ 只有 2 个拿到试探许可（并发保护）。

## 8. 常见问题

- 熔断阈值只看失败率不看样本量（1 次失败即熔断）。
- 重试不设上限或重试非幂等请求 → 放大故障。
- 重试预算超过上游超时 → 上游先超时但下游仍在处理。
- 所有下游共用一个线程池 → 一个慢下游耗尽全部资源（需舱壁）。
- 熔断后没有降级/告警，用户看到白屏。

## 9. 性能与风险

熔断状态需要跨实例同步（否则每个实例各自熔断），常用集中式配置或基于指标的自动熔断。`HALF_OPEN` 试探失败会反复 OPEN，注意退避。超时设太短会把慢请求误杀（需依据 P99 设定）。

## 10. 面试问题

1. 熔断器三种状态？答：CLOSED、OPEN、HALF_OPEN。
2. 如何防止重试风暴？答：限制次数、退避、只重试幂等请求。
3. 舱壁隔离是什么？答：每个下游独立资源池。
4. 熔断与限流的区别？答：保护调用方 vs 保护被调用方。
5. 超时怎么设？答：基于 P99 + 余量，且小于上游预算。

## 11. 验收标准

示例通过；独立练习覆盖阈值、三态迁移、超时与舱壁；能解释熔断/限流/降级的分工。

## 12. 参考资料

- [Resilience4j 文档：CircuitBreaker](https://resilience4j.readme.io/docs/circuitbreaker)
- [Martin Fowler：CircuitBreaker](https://martinfowler.com/bliki/CircuitBreaker.html)