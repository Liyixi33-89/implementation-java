# 概念归属与检索

同一概念只在主模块维护原理，其他模块和项目引用。主题 ID、前置与内容状态见 [主题目录](topic-catalog.json)；下表直接索引核心概念的主正文与使用边界。

| 概念 | 主正文 | 区分与边界 |
| --- | --- | --- |
| 键契约 | [java-equality](../01-java-core/oop/java-equality.md) | `equals`/`hashCode` 契约，不能用可变键 |
| 集合遍历 | [java-list](../01-java-core/collections/java-list.md) | `modCount` 结构修改检测与线程安全不同 |
| JVM 数据区 | [jvm-memory](../02-jvm/runtime-data-area/jvm-memory.md) | 堆/栈/元空间布局，不等于 JMM |
| JMM | [concurrency-jmm](../03-concurrency/volatile/concurrency-jmm.md) | 可见性/有序性/原子性，与 JVM 内存区分开 |
| 线程池 | [concurrency-thread-pool](../03-concurrency/thread-pool/concurrency-thread-pool.md) | 不把锁/AQS 正文塞进本篇 |
| 虚拟线程 | [concurrency-virtual-threads](../03-concurrency/virtual-threads/concurrency-virtual-threads.md) | 任务调度和下游资源上限分开；注意 JDK 21 pinning |
| TCP 连接与复用 | [eng-network-tcp](../08-engineering/network/eng-network-tcp.md) | 建连、半关闭和 TIME_WAIT；与 HTTP 持久连接、TLS 握手区分 |
| JWT 与 RBAC | [eng-auth-jwt](../05-framework/security/eng-auth-jwt.md) | 无状态失效靠短 TTL + 吊销；权限、资源归属与 CORS/CSRF/XSS 防线 |
| 连接池与停机 | [boot-lifecycle-hikari](../05-framework/spring-boot/boot-lifecycle-hikari.md) | 区分池耗尽等待与连接超时；停机顺序：摘流 → 在途结束 → 关池 |
| 序列化与日志 | [eng-serialization-log](../08-engineering/serialization/eng-serialization-log.md) | 雪花 ID 转字符串、ISO 时间、日志边界脱敏与异步丢日志取舍 |
| 分库分表 | [mysql-sharding](../04-database/mysql/sharding/mysql-sharding.md) | 分片键选型、广播查询与全局 Top-K 归并、在线改表双写切流 |
| MVCC | [mysql-mvcc](../04-database/mysql/isolation/mysql-mvcc.md) | 快照读可见性，不等于当前读/业务约束 |
| Redis 数据结构 | [redis-structures](../04-database/redis/data-structures/redis-structures.md) | 数据编码与分布式锁分开 |
| Redis 分布式锁 | [dist-lock](../07-distributed-system/distributed-lock/dist-lock.md) | 租约会失效，必要时配 fencing token |
| 幂等 | [dist-idempotency](../07-distributed-system/idempotency/dist-idempotency.md) | 核对请求指纹，不把全部唯一键冲突当成功 |
| Outbox | [dist-consistency](../07-distributed-system/consistency/dist-consistency.md) | 至少一次投递；不是 exactly-once |
| MQ 消费模式 | [mq-rocketmq](../06-middleware/rocketmq/mq-rocketmq.md) | 5.x gRPC 与旧 remoting API 不混用 |
| 预扣与对账 | [dist-design](../07-distributed-system/system-design/dist-design.md) | 可靠事实先于接受请求；不能直接用异步数字判异常 |
| 验收与等级 | [能力矩阵](competency-matrix.md) | 个人状态唯一真源在进度表 |
