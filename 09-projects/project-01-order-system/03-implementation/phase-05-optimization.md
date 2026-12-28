# 性能与故障治理切片：并发、死锁与压测

已交付：`MysqlOrderStoreConcurrencyTest`、`OrderBenchmarkRunner`、`MultiProcessNode`。

## 交付内容

- **并发与锁**：库存条件更新防超卖；`FOR UPDATE SKIP LOCKED` 领取 Outbox；1205 锁等待（约 1s）与 1213 死锁重试 3 次退避收敛。
- **跨进程**：`MultiProcessNode`（3 JVM 共享 MySQL）验证跨进程幂等与库存守恒。
- **基准**：`OrderBenchmarkRunner` 本地零依赖 HTTP 基准（非 MySQL/Redis/MQ 生产级压测）；结果只用于观察「有效成单 vs 库存拒绝 vs 幂等回放」的吞吐差异与尾延迟特征，**不填生产 QPS 数字**。
- **认证与内部端点**：`IdentityMode` 测试/可信身份；内部端点 `X-Internal-Token`（未配置仅回环）。

## Gate（已通过）

- 死锁/锁等待重试收敛；并发抢购恰好 N 个赢家；跨进程幂等 verified。
- 性能报告标注边界（未连接 MySQL/Redis/MQ 时不冒充生产压测）。

## 仍未完成（planned）

- Redis 集成、RocketMQ 集成、Spring Boot 集成、真实认证授权层（OAuth/登录）。
