# 用户与订单管理系统

目标：阶段一基础切片，阶段三业务可靠性。当前进度：**JDK 21 分层可运行工程已落地**（Domain / WAL 持久化与重放 / Application / JDK `HttpServer` 端点 / 本地基准压测 / **MySQL 8.0 InnoDB 适配器**）；真实 Spring Boot / Redis / RocketMQ 跨进程部署仍为 planned。

业务范围：用户自己的订单、商品/SKU、`available/locked/sold` 与 `reservation` 归属生命周期、支付取消竞争、事务性幂等指纹与恢复核查、本地事务 Outbox 与强审计、逐笔对账。

架构方向：端口与适配器（DIP）；所有业务事实写入在同一事务单元中提交，包含状态、预扣明细、库存、流水、Outbox 与审计记录。

状态定义（全仓库统一）：`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查真实环境验证证据 · `planned` 尚未实现。

认证边界（Demo 语义，不等于生产认证）：`OrderHttpServer` 默认 `TEST_HEADER` 模式，`X-User-Id` 是**测试身份注入**（客户端可伪造，不能描述为已完成真实认证）；`setIdentityMode(TRUSTED_PRINCIPAL)` 只接受认证层注入的 `X-Authenticated-User`。内部端点 `/api/internal/**` 由 `setInternalToken` 校验（未配置时仅允许回环访问）。

## 当前代码

[代码入口](code/README.md)：保留基础规则 `OrderLifecycleDemo.java`，并新增 `order.domain`、`order.infrastructure`、`order.application`、`order.interfaces`、`order.app` 分层工程，统一脚本 `run_examples.py` 全部编译运行通过。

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
