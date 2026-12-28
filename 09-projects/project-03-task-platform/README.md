# 分布式任务调度平台

目标：阶段四选做，主订单项目验收后实施。

状态定义（全仓库统一）：`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查的真实环境验证证据 · `planned` 尚未实现。

| 能力 | 状态 | 证据 |
| --- | --- | --- |
| 领域模型 / 调度器（租约/fencing、重试退避、取消、恢复） | implemented + tested | `TaskModels`、`TaskScheduler`、`TaskSchedulerTest` |
| 执行者 / HTTP 管理端点 / WAL 重放 | implemented + tested | `TaskWorker`、`TaskHttpServer`、`TaskScheduler` |
| 真实 MySQL 行锁抢占（`FOR UPDATE SKIP LOCKED` + fencing） | implemented + tested + **verified** | `MysqlTaskScheduler`、`MysqlTaskSchedulerTest`（本机 MySQL 8.0 独立测试库 `task_kb_test`，20 独立连接各抢 1 个任务不重复；并发注册；并发+批量恢复；Worker 驱动） |
| Fencing 外部副作用边界 | 仅 DB 状态受保护（旧 Worker 不能提交状态）；外部副作用未覆盖 | 见 `architecture.md` / `04-testing/test-cases.md` |
| MQ 触发执行、多实例分布式部署 | planned | — |

业务范围：任务注册、有限执行、重试、运行日志、超时、租约/fencing 与恢复。

架构方向：先单进程任务状态机，再 DB 抢占与租约；旧执行者失去 token 后不得提交结果。

## 当前代码

[代码入口](code/README.md)：保留 `TaskLeaseDemo.java`，新增 `task` 包分层工程（`TaskModels`、`TaskScheduler`、`TaskWorker`、`TaskHttpServer`、`TaskSchedulerTest`）。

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
