# 配置与服务治理拓展

目标：P2，非中级主线硬性项目。

状态定义（全仓库统一）：`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查的真实环境验证证据 · `planned` 尚未实现。

| 能力 | 状态 | 证据 |
| --- | --- | --- |
| 模型（严格 JSON 类型校验）/ 存储（乐观锁发布、回滚生成新版本、审计、WAL 重放） | implemented + tested | `ConfigModels`、`ConfigStore`、`ConfigStoreTest` |
| 客户端缓存 / 订阅 / HTTP 管理端点 | implemented + tested | `ConfigClient`、`ConfigHttpServer` |
| 一致性/安全边界（WAL 先写后改内存、审计重放、残缺尾记录、快照隔离、认证令牌、请求体上限、并发客户端） | implemented + tested | `ConfigSafetyRegressionTest`、新增回归断言 |
| 真实 MySQL 存储、长连接推送订阅、多实例分布式订阅 | planned | — |

**安全/一致性边界**（审查修复 CFG-001～013）：
- `ConfigStore` 先写 WAL 再改内存（WAL 失败不会「接口报 500 但内存已变」）；WAL 字段 base64 编码（制表符/换行/中文原样还原）；循环写完整 buffer；重放时截断残缺尾记录并恢复审计。
- `Store.get()` 返回快照拷贝（改它不影响存储）；JSON 做严格语法校验（`{invalid}` 被拒）。
- `ConfigHttpServer` 写操作要求 `X-Admin-Token`（未配置令牌则 401）；请求体上限 64KiB（超限 413）；`operator` 取认证层 `X-Operator` 头，请求体 operator 仅兜底并标注 `(claimed)`。
- `ConfigClient` 改用线程安全结构 + 刷新串行化；`lastSyncVersion(key)` 按 key 记录（不是全局游标）；单个 listener 抛异常不影响其他订阅者。
- `ConfigStore` WAL 写入/force 失败后 **fail-stop**（`walBroken()`，拒绝后续写入，需重启重放修复）；`create()` 同样返回快照。
- HTTP 请求体解析改为严格 JSON 对象（拒绝畸形/嵌套/未闭合/非法转义），不再用正则从畸形 JSON 提取字段。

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
