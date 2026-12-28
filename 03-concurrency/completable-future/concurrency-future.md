---
title: CompletableFuture 与超时
id: concurrency-future
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-thread-pool"]
tags: ["Java", "CompletableFuture", "Async"]
estimated_hours: 4
---

# CompletableFuture 与超时

## 1. 学习目标

用 `CompletableFuture` 编排并行任务（`thenApply`/`thenCompose`/`thenCombine`/`allOf`）；正确处理异常（`exceptionally`/`handle`）与超时（`orTimeout`）；知道默认线程池与自定义线程池的区别。

## 2. 前置知识

`concurrency-thread-pool`：[线程池执行流程与拒绝策略](../thread-pool/concurrency-thread-pool.md)。

## 3. 核心概念

- **创建**：`supplyAsync`（有返回值）、`runAsync`（无返回值）。
- **转换**：`thenApply`（同步转换）、`thenCompose`（扁平化嵌套 Future）。
- **组合**：`thenCombine`（合并两个）、`allOf`（全部完成）、`anyOf`（任一完成）。
- **异常**：`exceptionally`（兜底值）、`handle`（成功失败都处理）、`whenComplete`（观察）。
- **超时**：`orTimeout(duration, unit)` / `completeOnTimeout`。
- **默认池**：使用 `ForkJoinPool.commonPool`；阻塞任务应显式传自定义线程池。

## 4. 底层原理

`CompletableFuture` 实现 `Future` + `CompletionStage`，内部维护结果与一组依赖回调；完成时触发依赖。默认 `*Async` 方法使用公共 ForkJoinPool（`ForkJoinPool.commonPool()`）：其并行度默认是 `Runtime.availableProcessors() - 1`（处理器数为 1 时取 1），但可被系统属性 `-Djava.util.concurrent.ForkJoinPool.common.parallelism=N` 覆盖（`ForkJoinPool.getCommonPoolParallelism()` 是实际值）。阻塞任务会占满它影响其他使用方。`orTimeout` 基于定时调度器在超时后以 `TimeoutException` 完成该 future。未处理的异常在 `get/join` 时抛出（`ExecutionException`/`CompletionException`）。

## 5. 执行流程

提交异步任务 → 返回 `CompletableFuture` → 链式 `thenApply/thenCompose/thenCombine` → `allOf` 等待全部 → `get/join` 取结果；异常经 `exceptionally/handle` 处理；超时由 `orTimeout` 主动失败。

## 6. 代码示例

[CompletableFutureDemo.java](../examples/CompletableFutureDemo.java)：`supplyAsync + thenApply`、`thenCompose`、`thenCombine`、`allOf` 并行合并、`exceptionally` 兜底、`handle`、异常包装为 `ExecutionException`、`orTimeout` 超时。

```powershell
java 03-concurrency/examples/CompletableFutureDemo.java
```

期望 `PASS CompletableFutureDemo`。

## 7. 实战练习

1. 3 个并行调用用 `allOf` 合并结果（模拟远程查询）；
2. 用 `thenCompose` 串联"查用户 → 查订单"；
3. 一个任务抛异常，用 `exceptionally` 返回兜底值；
4. 用 `orTimeout(100ms)` 让 2 秒任务超时并断言 `TimeoutException`；
5. 说明为什么必须传自定义线程池而不是默认公共池。

## 8. 常见问题

- 用默认公共池跑阻塞 IO → 影响全进程。
- `get()` 不设超时 → 永久阻塞；`join()` 包装为 `CompletionException`。
- 异常被吞：没调 `exceptionally/handle` 且没 `get`。
- `thenApply` 里做阻塞 IO（应该用 `thenApplyAsync` 并传池）。
- `allOf` 只返回 `Void`，结果需要从各个 future 取。

## 9. 性能与风险

并行化减少总延迟但增加线程与下游压力；必须设超时与隔离。任务数 × 线程数要受控。失败重试要幂等。`anyOf` 的失败处理注意只取第一个完成的结果。

## 10. 面试问题

1. `thenApply` 与 `thenCompose` 的区别？答：扁平转换 vs 合并嵌套 Future。
2. `thenCombine` 与 `allOf`？答：两个合并 vs 多个等待。
3. 异常怎么处理？答：`exceptionally`/`handle`。
4. 如何设置超时？答：`orTimeout`/`completeOnTimeout`。
5. 为什么不让 CompletableFuture 用默认线程池？答：公共池共享，阻塞任务影响其他。

## 11. 验收标准

示例通过；独立练习覆盖并行合并、异常兜底、超时；能解释公共池风险。

## 12. 参考资料

- [JDK 21 CompletableFuture](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html)
- [JDK 21 CompletionStage](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletionStage.html)