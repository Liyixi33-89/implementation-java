# 概念归属与检索

同一概念只在主模块维护原理，其他模块和项目引用；主题 ID 见 topic-catalog.json。正文未交付时入口标记 planned，不生成空主题。

| 概念 | 主 ID/索引 | 区分与边界 |
| --- | --- | --- |
| 键契约 | [java-equality](../01-java-core/oop/java-equality.md) | equals/hashCode，不能用可变键 |
| 集合遍历 | [java-list](../01-java-core/collections/java-list.md) | 结构修改与线程安全不同 |
| JVM 数据区 | [jvm-memory](../02-jvm/runtime-data-area/README.md) | 堆/栈，不等于 JMM |
| JMM | [concurrency-jmm](../03-concurrency/volatile/README.md) | 可见性/有序性/原子性 |
| 线程池 | [concurrency-thread-pool](../03-concurrency/thread-pool/concurrency-thread-pool.md) | 不把锁/AQS 正文塞进本篇 |
| MVCC | [mysql-mvcc](../04-database/mysql/isolation/README.md) | 快照可见性，不等于业务约束 |
| Redis 数据结构 | [redis-structures](../04-database/redis/data-structures/README.md) | 数据编码与分布式锁分开 |
| Redis 分布式锁 | [dist-lock](../07-distributed-system/distributed-lock/README.md) | 租约会失效，必要时 fencing |
| 幂等 | [dist-idempotency](../07-distributed-system/idempotency/README.md) | 核对请求指纹，不把全部唯一键冲突当成功 |
| Outbox | [dist-consistency](../07-distributed-system/consistency/README.md) | 至少一次投递；不是 exactly-once |
| MQ 消费模式 | [mq-rocketmq](../06-middleware/rocketmq/README.md) | 5.x gRPC 与旧 remoting API 不混用 |
| 预扣与对账 | [dist-design](../07-distributed-system/system-design/README.md) | 可靠事实先于接受请求；不能直接用异步数字判异常 |
| 验收与等级 | [能力矩阵](competency-matrix.md) | 个人状态唯一真源在进度表 |
