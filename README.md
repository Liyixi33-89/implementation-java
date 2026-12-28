# Java Backend Growth · Java 后端进阶工程知识库

从初级到中级：**理解原理、独立负责模块、定位复杂问题**。目录按技术分类，学习按能力递进；不是靠文档数量或框架数量证明能力。

仓库：<https://github.com/Liyixi33-89/implementation-java>。本地直接使用当前根目录，不额外嵌套 `java-backend-growth/`。

## 从这里开始

1. [能力路线](00-overview/learning-roadmap.md) → [能力矩阵](00-overview/competency-matrix.md)。
2. [起步诊断与启动条件](00-overview/start-diagnostic.md)：先做 12 题诊断，再定起点。
3. [第一阶段详细清单](01-java-core/foundation-checklist.md) → [每周执行计划](00-overview/weekly-plan.md)。
4. 阅读单主题文档，运行示例，完成练习及验收，再记录 [学习进度](00-overview/learning-progress.md)。
5. 通过基础 Gate 后进入 [项目入口](09-projects/README.md)，先单体、再分布式。

## 三层结构

| 层 | 内容 | 解决的问题 |
| --- | --- | --- |
| Knowledge | 单主题正文、概念索引、官方资料 | 是什么、为什么、怎么运行 |
| Practice | Java 示例、练习、项目代码、测试与故障演练 | 能否实现、能否修复 |
| Competency | 能力矩阵、进度、证据、复盘、面试表达 | 是否达到岗位要求 |

## 模块导航

| 目录 | 范围 |
| --- | --- |
| [00-overview](00-overview/README.md) | 总路线、周计划、主题目录、术语、进度 |
| [01-java-core](01-java-core/README.md) | 语法、OOP、集合、泛型、异常、IO、反射、注解、Stream |
| [02-jvm](02-jvm/README.md) | 运行时数据区、类加载、GC、调优、故障分析 |
| [03-concurrency](03-concurrency/README.md) | 线程、JMM、锁、JUC、线程池、异步编排 |
| [04-database](04-database/README.md) | MySQL、Redis 与数据访问基础 |
| [05-framework](05-framework/README.md) | Spring、Boot、MVC、事务、MyBatis、安全 |
| [06-middleware](06-middleware/README.md) | RocketMQ 主线；Kafka、RabbitMQ、ES、Nginx 拓展 |
| [07-distributed-system](07-distributed-system/README.md) | 幂等、ID、锁、一致性、限流、熔断、系统设计 |
| [08-engineering](08-engineering/README.md) | 测试、Git、Maven、Linux、HTTP、Docker、可观测性 |
| [09-projects](09-projects/README.md) | 订单管理、高并发订单、任务调度；配置平台拓展 |
| [10-interview](10-interview/README.md) | 主题追问、场景题、项目表达 |
| [11-resources](11-resources/README.md) | 书籍、官方文档、源码、工具 |
| [.ai](.ai/README.md) | Agent 规则、提示词、十二节文档模板 |

## 当前交付边界

这是学习与实战知识库：[主题目录](00-overview/topic-catalog.json)记录内容成熟度与前置依赖，[示例清单](scripts/examples.json)登记 JDK 21 零第三方依赖的示例，[面试题库](10-interview/README.md)用于串联验证与复盘。

状态定义（全仓库统一）：`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查的真实环境验证证据 · `planned` 尚未实现。

当前交付边界：项目 01 具备本地 HTTP、WAL 重放、真实 MySQL 8.0 适配器（单事务/条件更新/`FOR UPDATE SKIP LOCKED`/死锁重试/跨进程 3 JVM 幂等验证）；项目 02 具备真实 Redis Lua 适配器、真实 MySQL 8.0 持久化、真实 RocketMQ Outbox 投递消费、跨进程 3 JVM 多实例并发、Redis Cluster/Sentinel 路由与故障切换、MySQL 主从复制、服务注册中心与网关；项目 03 与配置治理为本地分层切片（WAL + HTTP 端点）。详见 [项目总索引](09-projects/README.md)。

`docs/` 保留早期路线和两份评审大纲，作为历史参考；其中预扣恢复、幂等独立事务、QPS 示例、重叠排期等尚有风险，见 [历史方案边界登记](09-projects/legacy-review.md)。**不要直接把历史文件当已验证实施协议**。

## 本地验证

需要 Python 3.10+、JDK 21；无需 pip、Maven 或 Docker 即可运行初始检查：

```powershell
python -B scripts/validate_kb.py
python -B scripts/run_examples.py
python -B scripts/test_validate_kb.py
python -B scripts/test_rule_contracts.py
```

这些命令校验元数据、ID/前置关系、索引、链接、学习状态和规则契约，编译运行登记的 Java 示例，并验证门禁会拒绝违规样本。临时产物自动清理。[CI](.github/workflows/knowledge-base.yml)执行前三项；规则契约测试可在本地补跑。

**示例结果口径（PASS / SKIP / FAIL 分开统计）**：`run_examples.py` 末尾输出 `SUMMARY examples=N PASS=X SKIP=Y FAIL=Z`。
- `PASS`：真实执行并输出 `PASS <main>:` 标记（零依赖示例 = 规则/模型验证；带本地 jar 的示例 = 真实集成通过）。
- `SKIP`：示例自报跳过 —— 缺本地 jar 或 MySQL/Redis/RocketMQ/拓扑未启动，只做了离线模型/Schema 检查；**SKIP 不计入 PASS**。
- `FAIL`：编译/运行失败、超时或缺少 PASS 标记。
- 加 `--strict` 时任何 `SKIP` 也视为失败，用于「必须全部真实执行」的门禁；CI 绿色 ≠ 所有真实中间件都执行过（需看 SKIP 列表或设置 `KB_DB_PASSWORD` 等环境变量）。

## Agent 与贡献

Claude Code/Cursor 等先读 [AGENTS.md](AGENTS.md)，再按模块索引检索；其他工具不会自动加载所有规则时，请主动指定此文件。[贡献规范](CONTRIBUTING.md) 定义新增主题、练习、证据与评审流程。

进度默认全部 `not-started / L0`。示例测试通过只证明代码行为，不替用户完成验收；压测报告未执行前只能记录“未测”。
