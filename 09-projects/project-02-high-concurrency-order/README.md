# 高并发订单系统

目标：阶段二局部练习，阶段三至四综合。当前进度：**本地分层切片已交付**（双日志恢复 + 秒杀预扣 + Redis RESP/Lua 适配器 + 冻结收敛重建 + HTTP 端点 + 对照压测 + **真实 RocketMQ 5.3.1 Outbox 投递/消费** + **真实 MySQL 8.0 持久化**）；跨进程并发与集群压测仍为 planned。

业务范围：可靠预扣事实、请求幂等、锁定/确认/释放、重复/乱序消息、补偿、对账与重建。

架构方向：先单体建模再三业务服务；MQ 至少一次，Redis 非权威资金/库存账本，不假装跨系统原子。

## 当前代码

[代码入口](code/README.md)：`ReservationDemo.java`；统一脚本编译运行其断言。

## 项目文档

- [01-requirements/product-requirements.md](01-requirements/product-requirements.md)
- [01-requirements/business-rules.md](01-requirements/business-rules.md)
- [02-architecture/architecture.md](02-architecture/architecture.md)
- [02-architecture/database-design.md](02-architecture/database-design.md)
- [02-architecture/api-design.md](02-architecture/api-design.md)
- [03-implementation/phase-01-basic.md](03-implementation/phase-01-basic.md)
- [03-implementation/phase-02-order.md](03-implementation/phase-02-order.md)
- [03-implementation/phase-03-inventory.md](03-implementation/phase-03-inventory.md)
- [03-implementation/phase-04-mq.md](03-implementation/phase-04-mq.md)
- [03-implementation/phase-05-optimization.md](03-implementation/phase-05-optimization.md)
- [04-testing/test-cases.md](04-testing/test-cases.md)
- [04-testing/concurrency-test.md](04-testing/concurrency-test.md)
- [04-testing/failure-test.md](04-testing/failure-test.md)
- [05-review/technical-decisions.md](05-review/technical-decisions.md)
- [05-review/problems-and-solutions.md](05-review/problems-and-solutions.md)
- [05-review/interview-summary.md](05-review/interview-summary.md)
- [06-reports/benchmark-report.md](06-reports/benchmark-report.md)
- [06-reports/retrospective.md](06-reports/retrospective.md)

## Gate

规则 Demo 通过 → 独立编码与边界测试 → 真实持久层/协议 → 并发/故障 → 实际报告。每步需证据；最小代码通过不自动标 completed。
