# 配置与服务治理拓展

目标：P2，非中级主线硬性项目。当前进度：**JDK 21 零第三方依赖分层切片已落地**（类型校验、乐观锁版本发布、回滚生成新版本、审计、客户端缓存/订阅、HTTP 管理端点、WAL 重放）；真实 MySQL 与分布式订阅仍 planned。

业务范围：配置版本、发布回滚、校验、审计、客户端缓存与订阅。

架构方向：先单机版本化配置，再分布式订阅；只做扩展，不默认引入注册中心全家桶。

## 当前代码

[代码入口](code/README.md)：保留 `ConfigVersionDemo.java`，新增 `cfg` 包分层工程（`ConfigModels`、`ConfigStore`、`ConfigClient`、`ConfigHttpServer`、`ConfigStoreTest`）。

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
