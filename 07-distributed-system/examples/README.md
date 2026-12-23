# 分布式系统 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [IdempotencyDemo](IdempotencyDemo.java) | dist-idempotency | claim、请求指纹、回放、进行中、租约恢复核查、业务反查回填 |
| [ConsistencyDemo](ConsistencyDemo.java) | dist-consistency | Outbox 同事务、claim 租约、owner 确认、至少一次、消费幂等、对账 |
| [DistributedLockDemo](DistributedLockDemo.java) | dist-lock | 互斥、token 释放、过期、续期、fencing token、误删防护 |
| [DistributedIdDemo](DistributedIdDemo.java) | dist-id | 雪花解码、序列、小幅/大幅时钟回拨、worker 隔离、号段、INCR |
| [RateLimitDemo](RateLimitDemo.java) | dist-limit | 固定窗口突刺、滑动窗口、令牌桶、漏桶、集群放大 |
| [ServiceDiscoveryDemo](ServiceDiscoveryDemo.java) | dist-discovery | 注册、心跳 TTL 剔除、不健康过滤、版本过滤、配置默认值 |
| [LoadBalancingDemo](LoadBalancingDemo.java) | dist-balancing | 轮询、加权、最少连接、一致性哈希、空列表报错、粘性会话 |
| [CircuitBreakerDemo](CircuitBreakerDemo.java) | dist-breaker | 三态迁移、失败率阈值、HALF_OPEN 试探、超时、舱壁隔离 |
| [HighAvailabilityDemo](HighAvailabilityDemo.java) | dist-ha | 主备切换不抖动、quorum 读写、脑裂、重试预算、可用性计算 |
| [SystemDesignDemo](SystemDesignDemo.java) | dist-design | 预扣状态机、幂等、超时释放、重建一致、不超卖 |
| [DistributedTransactionDemo](DistributedTransactionDemo.java) | dist-transaction | TCC Try/Confirm/Cancel、空回滚、防悬挂、Saga 逆序补偿 |

JDK 21，直接运行 `java 07-distributed-system/examples/RateLimitDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例是内存语义模拟，未连接真实 Redis/消息队列。