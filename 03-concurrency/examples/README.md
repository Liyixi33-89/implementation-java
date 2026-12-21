# 并发编程 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [ThreadPoolDemo](ThreadPoolDemo.java) | concurrency-thread-pool | 有界队列、核心/最大线程、拒绝、退出 |
| [JmmDemo](JmmDemo.java) | concurrency-jmm | volatile 可见性、start/join/CountDownLatch happens-before、final 发布 |
| [MonitorDemo](MonitorDemo.java) | concurrency-monitor | 互斥、可重入、wait/notify 守卫、BLOCKED 状态 |

JDK 21，直接运行 `java 03-concurrency/examples/MonitorDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例用锁存器与超时控制时序，不做性能压测。