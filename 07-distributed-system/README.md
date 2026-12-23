# 分布式系统

当前入口是模块规划索引。标记 planned 的主题尚无正文，不代表已学习或已验证。

先看前置 ID，再选择单主题正文；个人状态统一登记在 [学习进度](../00-overview/learning-progress.md)。

## 子目录

- [distributed-id](distributed-id/README.md)
- [distributed-lock](distributed-lock/README.md)
- [distributed-transaction](distributed-transaction/README.md)
- [consistency](consistency/README.md)
- [idempotency](idempotency/README.md)
- [service-discovery](service-discovery/README.md)
- [load-balancing](load-balancing/README.md)
- [rate-limiting](rate-limiting/README.md)
- [circuit-breaker](circuit-breaker/README.md)
- [high-availability](high-availability/README.md)
- [system-design](system-design/README.md)

## 主题目录

| ID | 主题 | 内容 | 目标 |
| --- | --- | --- | --- |
| `dist-id` | [全局 ID 与时钟回拨](distributed-id/dist-id.md) | reviewed | L3 |
| `dist-lock` | [Redis 锁、租约与 fencing](distributed-lock/dist-lock.md) | reviewed | L3 |
| `dist-idempotency` | [事务性幂等与请求指纹](idempotency/dist-idempotency.md) | reviewed | L3 |
| `dist-consistency` | [Outbox、补偿与对账](consistency/dist-consistency.md) | reviewed | L3 |
| `dist-transaction` | [AT、TCC 与 Saga 实验](distributed-transaction/dist-transaction.md) | reviewed | L3 |
| `dist-discovery` | [注册发现与配置](service-discovery/dist-discovery.md) | reviewed | L3 |
| `dist-balancing` | [负载均衡与路由](load-balancing/dist-balancing.md) | reviewed | L3 |
| `dist-limit` | [容量、限流与背压](rate-limiting/dist-limit.md) | reviewed | L3 |
| `dist-breaker` | [熔断、超时与隔离](circuit-breaker/dist-breaker.md) | reviewed | L3 |
| `dist-ha` | [高可用与恢复目标](high-availability/dist-ha.md) | reviewed | L3 |
| `dist-design` | [预扣状态、恢复与重建](system-design/dist-design.md) | reviewed | L4 |
