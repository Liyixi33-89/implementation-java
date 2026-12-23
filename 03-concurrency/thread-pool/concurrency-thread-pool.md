---
title: 线程池执行流程与拒绝策略
id: concurrency-thread-pool
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-threads", "concurrency-queue"]
tags: ["Java", "JUC", "ThreadPoolExecutor"]
estimated_hours: 4
---

# 线程池执行流程与拒绝策略

## 1. 学习目标

解释七参数与任务提交流程，实现有界队列/命名线程/拒绝观测/业务隔离；用实验验证满载行为，不只背线程数公式。

## 2. 前置知识

`concurrency-threads`：[线程索引](../thread-basics/README.md)；`concurrency-queue`：[JUC 索引](../juc/README.md)。需会 Runnable、锁等待、阻塞队列及中断。

## 3. 核心概念

corePoolSize、maximumPoolSize、keepAliveTime、unit、workQueue、threadFactory、handler。排队等待不是业务执行，活跃数/队列/拒绝数应分别记录。

## 4. 底层原理

JDK 21 `ThreadPoolExecutor.execute`：尝试核心 Worker → 入队并复查运行状态/worker 数 → 扩到 maximum → reject。`Worker` 驱动 `runWorker`，`getTask` 获取任务。`shutdown` 停接新任务但处理存量；`shutdownNow` 尝试中断并返回未开始任务，不保证任务立刻停止。

## 5. 执行流程

```mermaid
flowchart TD
    A[execute] --> B{少于 core?}
    B -->|是| C[尝试 addWorker]
    B -->|否| D{队列可入?}
    C -->|失败| D
    D -->|是| E[复查运行状态和 worker]
    D -->|否| F{少于 max 且创建成功?}
    F -->|是| G[执行]
    F -->|否| H[reject]
```

队列大小决定何时扩线程；无界队列常使 maximum 长期不起作用。

## 6. 代码示例

[ThreadPoolDemo.java](../examples/ThreadPoolDemo.java) 用 CountDownLatch 控制执行，不依赖 sleep 猜时序；core=1、max=2、queue=1，提交第 4 项触发拒绝。

```powershell
java 03-concurrency/examples/ThreadPoolDemo.java
```

测试验证活跃任务、排队、拒绝、完成和退出；这不是性能压测。

## 7. 实战练习

实现不同业务的线程池注册器：自定义线程名、有限队列、拒绝记录、任务等待/执行耗时指标、正常关闭。独立测慢库存调用不影响订单查询池。超时监控只报警不代表可强制终止；任务需协作响应中断。

## 8. 常见问题

- Executors 工厂不是一律禁止，但必须明白无界队列/线程数风险。
- CallerRunsPolicy 会让提交线程执行，可能阻塞网关/事务线程。
- submit 的异常可能留在 Future，不能只靠 UncaughtExceptionHandler。

## 9. 性能与风险

以工作负载和测量推导容量：并发约为吞吐率 × 服务时间（单位一致）。CPU 核数和 2N 是起点而非答案；还要约束 DB/MQ 连接等下游资源。队列过长增加内存与尾延迟，重试还会放大负载。面向阻塞任务可对比 [JDK 21 虚拟线程](../virtual-threads/concurrency-virtual-threads.md)：调度方式改变，但下游容量限制仍在。

## 10. 面试问题

1. 七参数各解决什么问题？
2. 为什么先排队再扩到 maximum？
3. 无界队列下 max 有何意义？
4. AbortPolicy 与 CallerRunsPolicy 如何选？
5. 如何发现任务堆积？
6. submit 如何取异常？
7. shutdownNow 是否立刻停止？
8. 如何为慢下游隔离资源？
9. 任务超时与中断有什么区别？
10. 如何证明配置更好？回答需有实际负载、尾延迟和资源指标。

## 11. 验收标准

示例通过；独立实现注册器与饱和/拒绝/异常/关闭测试；说明隔离边界；不同容量实验记录真实数据，不编造 QPS。达到 L3 后记录个人证据；故障定位另评 L4。

## 12. 参考资料

- [JDK 21 ThreadPoolExecutor](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html)
- [OpenJDK 21 源码](https://github.com/openjdk/jdk21u/blob/master/src/java.base/share/classes/java/util/concurrent/ThreadPoolExecutor.java)
