# 分布式系统 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [IdempotencyDemo](IdempotencyDemo.java) | dist-idempotency | claim、请求指纹、回放、进行中、租约恢复核查、业务反查回填 |
| [ConsistencyDemo](ConsistencyDemo.java) | dist-consistency | Outbox 同事务、claim 租约、owner 确认、至少一次、消费幂等、对账 |
| [DistributedLockDemo](DistributedLockDemo.java) | dist-lock | 互斥、token 释放、过期、续期、fencing token、误删防护 |
| [DistributedIdDemo](DistributedIdDemo.java) | dist-id | 雪花解码、序列、小幅/大幅时钟回拨、worker 隔离、号段、INCR |
| [RateLimitDemo](RateLimitDemo.java) | dist-limit | 固定窗口突刺、滑动窗口、令牌桶、漏桶、集群放大 |

JDK 21，直接运行 `java 07-distributed-system/examples/RateLimitDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例是内存语义模拟，未连接真实 Redis/消息队列。