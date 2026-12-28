# 初始代码验证记录（不是个人验收）

- 日期：2026-12-08
- 环境：Windows 11 / PowerShell；Python 3.12.9；Temurin javac 21.0.12.1。
- 执行：`python -B scripts/run_examples.py`
- 实际结果：退出码 0，8 个 Java 源文件均通过 `javac --release 21 -encoding UTF-8` 编译并运行。

| 示例 | 实际覆盖 |
| --- | --- |
| NumericDemo | 十进制求和、scale、舍入、整型溢出 |
| EqualityDemo | 不可变键、可变键反例、哈希冲突 |
| CollectionsDemo | fail-fast 单线程反例、安全删除、重载、防御性拷贝 |
| ThreadPoolDemo | core → queue → max → reject、完成与退出 |
| OrderLifecycleDemo | 锁定、支付、取消、不足拒绝、总量 |
| ReservationDemo | 意图记录、请求指纹、重复确认与补偿 |
| TaskLeaseDemo | token 递增、旧执行者拒绝、租约到期 |
| ConfigVersionDemo | 版本竞争、回滚发布新版本 |

首次示例检查遇到 JSON UTF-8 BOM 读取错误，兼容 utf-8-sig 后重跑通过。结构检查初次发现此报告链接尚未创建，补齐后再执行。

知识库结构校验：`python -B scripts/validate_kb.py` 退出码 0；89 个主题（4 篇正文 / 85 项 planned）、89 行个人进度、223 个当前 Markdown、8 个登记示例。外部 URL 未抓取，历史草案不作语义通过结论。

门禁反向测试：`python -B scripts/test_validate_kb.py` 退出码 0，7/7 通过。验证正常仓库通过，以及重复 ID、未知前置、前置循环、无证据 completed、坏相对链接、缺失标准章节六种违规被拒绝。

规则契约测试：`python -B scripts/test_rule_contracts.py` 退出码 0，8/8 通过。验证四份规则过薄、提示词缺失、`.gitattributes` 缺失、`.gitignore` 缺构建产物、CI 工作流缺失、规则引用未知主题 ID、缺起步诊断七类情况会被拒绝；过程中修复了校验器在文件缺失时抛异常而非报告失败的问题。

规则现状：四份规则各约 2200-2700 字符，含输入输出、分级处理、禁止项；四份提示词各约 1250-1410 字符，含步骤与输出格式；另有 `.gitignore`、`.gitattributes`、CI 工作流与起步诊断。

## 基础阶段补充（2026-12-18）

新增 6 篇正文与 6 个示例：`java-control`、`java-oop`、`java-records`、`java-strings`、`java-map`、`java-hashmap`。

`python -B scripts/run_examples.py`：14/14 通过（`javac 21.0.12.1`）。过程中修正自身缺陷：`MapDemo` 先放入 null 再 `Map.copyOf` 触发 NPE（改为断言 copyOf 拒绝 null），以及同一作用域重复声明局部变量。`validate_kb.py` 通过：89 主题中 10 篇正文、79 篇 planned、14 个示例。

个人进度仍全部 `not-started / L0`——示例通过不等于学习者验收。

## 阶段一第二批（2026-12-21）

新增 7 篇正文与 7 个示例：`java-generics`、`java-exceptions`、`java-lambda`、`java-stream`、`java-optional`、`java-ordering`、`java-lru`。

`python -B scripts/run_examples.py`：21/21 通过（`javac 21.0.12.1`）。过程中修正 `GenericsDemo` 对基本类型 `double` 误用 `.equals` 的编译错误。`validate_kb.py` 通过：89 主题中 17 篇正文、72 篇 planned、21 个示例；门禁反向 7/7、规则契约 8/8 通过。

个人进度仍全部 `not-started / L0`。

## 阶段一第三批（2026-12-21）

新增 6 篇正文与 6 个示例：`java-io`、`java-nio`、`java-reflection`、`java-annotations`、`java-proxy`、`java-spi`。

`python -B scripts/run_examples.py`：27/27 通过（`javac 21.0.12.1`）。过程中修正三处示例缺陷：`NioDemo` 误用 `FileChannel.configureBlocking`（改为 `Selector` + `SocketChannel` 本地回环）、`NioDemo` 在 Windows 上映射文件删除失败（改为容忍并提示）、`ReflectionDemo` 静态方法非 public（改为 public）；`SpiDemo` 改用真实临时 `META-INF/services` 目录 + `URLClassLoader` 加载，并清理临时目录。

`validate_kb.py` 通过：89 主题中 23 篇正文、66 篇 planned、27 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段一第四批（2026-12-21，工程类）

新增 7 篇正文与 7 个示例：`eng-http`、`eng-api`、`eng-junit`、`eng-debug`、`eng-git`、`eng-maven`、`eng-linux`（示例位于 `08-engineering/examples/`）。

`python -B scripts/run_examples.py`：34/34 通过（`javac 21.0.12.1`）。过程中修正 `DebugDemo` 的 for 循环语法与断言方向、`MavenDemo` 的最近优先仲裁期望（应选直接依赖 2.0）、`GitDemo` 的泛型拼写与冲突模型简化。

`validate_kb.py` 通过：89 主题中 30 篇正文、59 篇 planned、34 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段一第五批（2026-12-21，阶段一收尾）

新增 5 篇正文与 5 个示例：`db-sql`、`db-jdbc`、`spring-intro`、`boot-intro`、`eng-security`（示例位于 `04-database/mysql/examples/` 与 `05-framework/examples/`）。

`python -B scripts/run_examples.py`：39/39 通过（`javac 21.0.12.1`）。过程中修正 `JdbcDemo` 缺 `queryNames()` 方法、`BootIntroDemo` 的 `final` 类无法匿名继承；`validate_kb.py` 修正 `spring-intro` 前置链接层级。

`validate_kb.py` 通过：89 主题中 35 篇正文、54 篇 planned、39 个示例；**阶段一 34 个主题全部有正文**；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段二第一批（2026-12-21）

新增 6 篇正文与 6 个示例：`jvm-memory`、`jvm-gc`、`concurrency-jmm`、`concurrency-monitor`、`mysql-index`、`mysql-mvcc`（示例位于 `02-jvm/examples/`、`03-concurrency/examples/`、`04-database/mysql/examples/`）。

`python -B scripts/run_examples.py`：45/45 通过（`javac 21.0.12.1`）。过程中修正 `IndexDemo` 范围查询期望顺序、`JmmDemo` 改用真实 `volatile` 字段并清理未使用变量、`MonitorDemo` 用持锁线程 sleep 而非 wait 来验证 BLOCKED 状态。

`validate_kb.py` 通过：89 主题中 41 篇正文、48 篇 planned、45 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段二第二批（2026-12-22，并发收尾）

新增 6 篇正文与 6 个示例：`concurrency-threads`、`concurrency-aqs`、`concurrency-atomic`、`concurrency-queue`、`concurrency-future`、`concurrency-map`（示例位于 `03-concurrency/examples/`）。

`python -B scripts/run_examples.py`：51/51 通过（`javac 21.0.12.1`）。过程中修正 `BlockingQueueDemo` 误用 `put` 带超时重载（应使用 `offer(e, timeout, unit)`）、`ConcurrentMapDemo` 并发向普通 `ArrayList` 添加丢元素（值改用 `CopyOnWriteArrayList`）。

`validate_kb.py` 通过：89 主题中 47 篇正文、42 篇 planned、51 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段二第三批（2026-12-22，Redis + Spring 核心）

新增 8 篇正文与 8 个示例：`spring-bean`、`spring-aop`、`spring-transaction`（示例位于 `05-framework/examples/`）与 `redis-structures`、`redis-persistence`、`redis-cache`、`redis-consistency`、`redis-ha`（示例位于 `04-database/redis/examples/`）。

`python -B scripts/run_examples.py`：59/59 通过（`javac 21.0.12.1`）。过程中修正 `SpringBeanDemo` 的 final 类无法继承与后处理器替换实例丢失初始化状态、`SpringTransactionDemo` 未捕获异常调用。

`validate_kb.py` 通过：89 主题中 55 篇正文、34 篇 planned、59 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段二收尾（2026-12-22，阶段二完成）

新增 7 篇正文与 7 个示例：`mysql-lock`、`mysql-optimize`、`spring-mvc`、`spring-validation`、`jvm-loading`、`jvm-tuning`、`jvm-oom`（示例位于 `04-database/mysql/examples/`、`05-framework/examples/`、`02-jvm/examples/`）。

`python -B scripts/run_examples.py`：66/66 通过（`javac 21.0.12.1`）。过程中修正 `MysqlOptimizeDemo` 延迟关联成本模型（区分索引扫描与回表）、`ValidationDemo` 错误数量断言（6 而不是 5）、`JvmTuningDemo` 诊断优先级与泄漏检测逻辑、`JvmOomDemo` 字段访问写法与引用链断言方向。

`validate_kb.py` 通过：89 主题中 62 篇正文、27 篇 planned、66 个示例；**阶段二 28 个主题全部有正文**；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段三第一批（2026-12-22）

新增 6 篇正文与 6 个示例：`mybatis-execution`、`boot-config`、`eng-docker`、`eng-ci`、`eng-it`、`eng-observe`（示例位于 `05-framework/examples/`、`08-engineering/examples/`）。

`python -B scripts/run_examples.py`：72/72 通过（`javac 21.0.12.1`）。过程中修正 `IntegrationTestDemo` 的 `Container` 基类被声明为 final 导致子类无法继承，以及 `boot-config.md` 引用的示例类名不一致。

`validate_kb.py` 通过：89 主题中 68 篇正文、21 篇 planned、72 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段三第二批（2026-12-22，MQ 与分布式）

新增 6 篇正文与 6 个示例：`mq-rocketmq`（`06-middleware/examples/`）、`dist-consistency`、`dist-idempotency`、`dist-lock`、`dist-id`、`dist-limit`（`07-distributed-system/examples/`）。

`python -B scripts/run_examples.py`：78/78 通过（`javac 21.0.12.1`）。过程中修正 `DistributedLockDemo` 续期后释放时间超过新过期时间的问题。

`validate_kb.py` 通过：89 主题中 74 篇正文、15 篇 planned、78 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段三第三批（2026-12-22，分布式主体）

新增 6 篇正文与 6 个示例：`dist-discovery`、`dist-balancing`、`dist-breaker`、`dist-ha`、`dist-design`（`07-distributed-system/examples/`）与 `middleware-nginx`（`06-middleware/examples/`）。

`python -B scripts/run_examples.py`：84/84 通过（`javac 21.0.12.1`）。过程中修正 `LoadBalancingDemo` 一致性哈希的哈希函数（加入 splitmix64 混合解决分布聚集）、`CircuitBreakerDemo` 的阈值测试重构与等待期时间点、`NginxDemo` 未知路径断言（返回 null 而非回退）并补充默认 location 用例。

`validate_kb.py` 通过：89 主题中 80 篇正文、9 篇 planned、84 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段三第四批（2026-12-22，设计类收尾）

新增 4 篇正文与 4 个示例：`eng-solid`、`eng-clean`、`eng-patterns`、`eng-ddd`（`08-engineering/examples/`）。阶段三 22 个主题全部有正文。

`python -B scripts/run_examples.py`：88/88 通过（`javac 21.0.12.1`）。过程中修正 `SolidDemo` 的 `Order` 字段访问写法与 `DddDemo` 缺失的 `Money.multipliedBy`。

`validate_kb.py` 通过：89 主题中 84 篇正文、5 篇 planned（阶段四拓展）、88 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 阶段四拓展收尾（2026-12-23，全库 89 主题正文完成）

新增 5 篇正文与 5 个示例：`mysql-replication`（`04-database/mysql/examples/`）、`mq-kafka`、`mq-rabbitmq`、`middleware-es`（`06-middleware/examples/`）、`dist-transaction`（`07-distributed-system/examples/`）。

`python -B scripts/run_examples.py`：93/93 通过（`javac 21.0.12.1`）。

`validate_kb.py` 通过：89 主题全部有正文（89 篇正文 / 0 planned / 93 个示例）；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 项目一分层可运行工程落地（2026-12-23）

在 `09-projects/project-01-order-system/code/` 新增纯 JDK 21 零第三方依赖分层工程（`OrderDomain`、`WalOrderStore`、`OrderApplication`、`OrderHttpServer`、`OrderBenchmarkRunner`），更新 `scripts/run_examples.py` 支持编译期类路径复用，全部登记到 `scripts/examples.json`。

- `python -B scripts/run_examples.py`：98/98 通过（`javac 21.0.12.1`）。
- 本地 HTTP 基准压测实测（`OrderBenchmarkRunner --bench`，Windows 11 / 16 CPUs / 本地 WAL）：三组 300 请求对照实测与对账归档于 `09-projects/project-01-order-system/06-reports/benchmark-report.md`。
- `validate_kb.py` 通过：89 主题（89 正文 / 0 planned）、98 个示例；门禁反向 7/7、规则契约 8/8 通过。个人进度仍全部 `not-started / L0`。

## 一致性与元数据收口（2026-12-23）

- 将早期 6 篇正文（`java-control`、`java-oop`、`java-records`、`java-strings`、`java-map`、`java-hashmap`）的元数据 `verification` 同步为 `verified`（对应示例均已通过 `run_examples.py`），至此全部 89 篇正文均为 `reviewed` + `verified`。
- 更新 `00-overview/glossary.md`（9 处由目录索引改为指向各自正式 `.md` 正文）及清理 `java-equality`、`java-list`、`concurrency-jmm`、`08-engineering/unit-testing/README.md`、`04-database/mysql/examples/README.md` 中的过时 `planned` 链接。
- 扩写最早一批偏薄的 8 篇核心基础正文（`java-types`、`java-control`、`java-strings`、`java-oop`、`java-equality`、`java-records`、`java-list`、`java-map`）的底层原理、边界陷阱与面试问答。

## 盲区补齐：TCP 主题与项目二恢复契约（2026-12-24）

- 新增 2 个主题：`concurrency-virtual-threads`（提交 `bdcbf71`）与 `eng-network-tcp`（草稿定稿为 `reviewed` + `verified`，配 `TcpLifecycleDemo` 回环分帧/读超时/半关闭示例）。
- 补充 `00-overview/glossary.md` 虚拟线程与 TCP 条目。
- `python -B scripts/run_examples.py`：100/100 通过（`javac 21.0.12.1`）。
- `validate_kb.py` 通过：91 主题（91 正文 / 0 planned）、323 Markdown、100 示例；门禁反向 7/7、规则契约 8/8 通过。
- 项目二新增 `09-projects/project-02-high-concurrency-order/02-architecture/local-reservation-recovery.md`（双日志恢复契约）并更新 `04-testing/failure-test.md` 验收矩阵。

## 项目二本地预扣恢复切片落地（2026-12-24）

新增 `09-projects/project-02-high-concurrency-order/code/reservation/` 四个类（`ReservationModels`、`DualLogStore`、`ReservationCoordinator`、`LocalRecoverySliceTest`），实现双 Append-Only 日志（META + CRC32 + FileChannel force）、重开重放、跨日志一致性校验、由回执推导库存、UNKNOWN 冻结与补终态恢复，并登记到 `scripts/examples.json`。

- `python -B scripts/run_examples.py`：104/104 通过（`javac 21.0.12.1`）。
- 覆盖：正常/重放/冲突/缺货、`AFTER_INIT`/`AFTER_DISPATCHED`/`AFTER_RECEIPT` 中断恢复、末尾截断/校验和篡改/epoch 不符/缺失日志拒绝启动。
- 边界：仅临时目录 + 显式注入点，不连接 Redis/MySQL/MQ，不做真实进程强杀、掉电与多进程并发。

## 工程盲区补齐：JWT/RBAC、分库分表、连接池与停机、序列化与日志（2026-12-24）

新增 4 个专题（均十二节 + JDK 21 示例，登记 `examples.json`）：

- `eng-auth-jwt`（`05-framework/security/`）+ `AuthzJwtDemo`：HS256 签发/验签、过期、篡改、`jti` 吊销、RBAC 权限与资源归属、CORS/CSRF/XSS/SQL 注入防线。
- `mysql-sharding`（`04-database/mysql/sharding/`）+ `ShardingDemo`：取模分片路由、广播查询、跨分片 Top-K 归并、在线改表双写切流。
- `boot-lifecycle-hikari`（`05-framework/spring-boot/`）+ `PoolLifecycleDemo`：池耗尽等待超时、连接泄漏、优雅停机摘流状态机。
- `eng-serialization-log`（`08-engineering/serialization/`）+ `JsonLogDemo`：雪花 ID 转字符串、ISO-8601 时间、脱敏、异步日志丢弃、反序列化白名单。

`python -B scripts/run_examples.py`：108/108 通过；`validate_kb.py` 95 主题 / 0 planned / 108 示例；门禁反向 7/7、规则契约 8/8 通过。

## 项目二秒杀预扣切片落地（2026-12-24）

新增 `09-projects/project-02-high-concurrency-order/code/seckill/` 六个类：`SeckillModels`（含 `StockStore` 端口）、`InMemoryStockStore`（与 Lua 语义对齐的内存替身）、`RespStockStore`（JDK 原生 Socket 实现 RESP，`EVAL` 执行 §3.6 Lua）、`SeckillStore`（本地事务 + WAL 替身）、`SeckillService`（意图优先主链路、崩溃恢复扫描、二次确认对账）、`SeckillSliceTest`（切片验收）。全量注册到 `scripts/examples.json` 并按依赖顺序排列。

- `python -B scripts/run_examples.py`：114/114 通过（`javac 21.0.12.1`）；默认走内存替身，离线可复现。
- 真实 Redis 3.0.504 冒烟通过（`RespStockStore 127.0.0.1 6379`）：RESP 编解码 + 预扣/幂等/库存不足(-1)/epoch(-3)/未初始化(-2)/归还幂等。
- 覆盖：正常/重复/冲突/售罄/活动关闭、`AFTER_INIT`/`AFTER_REDIS`/`AFTER_LOCK` 恢复、receipt 丢失→`RECONCILING`、二次确认对账（A/B/C 分级）、旧 epoch 拒绝、30 并发不超卖、Outbox 租约。
- 边界：DB 仍为 WAL 替身（未接真实 MySQL）；未引入 MQ、HTTP 端点、跨进程并发与冻结收敛重建。

## 项目二秒杀切片续：HTTP 端点、冻结收敛重建与对照压测（2026-12-24）

新增 `SeckillHttpServer`（JDK `HttpServer` + 有界线程池，`/seckill/reserve`、`/seckill/result/{no}`、订单 pay/cancel、`/internal/reconcile/{id}`、`/internal/rebuild/{id}`，按 docs/03 §4.3 返回语义，含每用户限流 429）、`SeckillRebuildTest`（§10.5 八步：epoch fencing、REBUILDING 拒写、负可售停重建、在途未收敛不重建、失败用新 epoch 重试）、`SeckillBenchmarkRunner`（`--bench` 两组对照）。

- `Activity` 增加 `rebuilding`；`SeckillStore` 增加 `beginRebuild`/`finishRebuild` 与 WAL 重放；`SeckillService` 增加重建窗口拒写与 `rebuildRedis`；`SeckillSliceTest`/重建测试/HTTP 测试全部通过。
- `python -B scripts/run_examples.py`：117/117 通过。
- 本地对照压测实测写入 `06-reports/benchmark-report.md`：充足库存 1000 → 151.2 created/s（P50 77.50ms / P95 99.50ms / P99 108.52ms）；高竞争库存 50 → 总请求 276.2 req/s 但有效成单 46.0/s（P50 36.85ms），两组对账 0 差异。
- 边界：仍为内存 Redis 替身 + WAL 存储替身，未接真实 MySQL/MQ/Redis 集群。

## 项目三与配置平台工程化（2026-12-24）

- `project-03-task-platform`：新增 `code/task/` 五个类（`TaskModels`、`TaskScheduler`、`TaskWorker`、`TaskHttpServer`、`TaskSchedulerTest`），实现任务注册幂等/冲突、租约 fencing token、重试退避与 DEAD、取消、超时抢占、20 线程抢占互斥、过期租约恢复、WAL 重放、HTTP 管理端点。
- `extension-config-platform`：新增 `code/cfg/` 五个类（`ConfigModels`、`ConfigStore`、`ConfigClient`、`ConfigHttpServer`、`ConfigStoreTest`），实现类型校验、乐观锁版本发布、回滚生成新版本、审计、客户端缓存/订阅、10 线程并发 CAS 冲突、WAL 重放、HTTP 管理端点。
- 10 个入口登记到 `scripts/examples.json`；`python -B scripts/run_examples.py`：127/127 通过；结构校验 95 主题 / 0 planned / 127 示例；门禁反向 7/7、规则契约 8/8 通过。
- 边界：两个工程均为单进程 + WAL 替身，未接真实 MySQL/MQ/分布式部署；`project-01` 接 MySQL80 与 `project-02` 真实 MQ 因需引入第三方客户端依赖，待用户确认。

## 面试专题与示例复验（2026-12-23）

- 补齐 [面试题库](../../10-interview/README.md)的 8 个专题，共 40 题。题内区分原理、故障和动手断言，模拟结果不当成真实中间件证据。
- 增加 [JDK 21 虚拟线程](../../03-concurrency/virtual-threads/concurrency-virtual-threads.md)专题与示例；同时验证数值构造和溢出、JMM 发布、缓存过期，以及订单 HTTP 竞争与库存断言。
- Windows 11、JDK 21.0.12.1、Python 3.11.9。`python -B scripts/run_examples.py` 退出 0，日志为 `PASS examples: 99 compiled and executed; no learner progress changed.`；`test_validate_kb.py` 7/7、`test_rule_contracts.py` 8/8 通过。
- 未重跑完整压测，未引入第三方依赖或验证真实 MySQL、Redis、RocketMQ。个人学习状态未改变；新增主题以 `not-started / L0` 登记。

## 真实 MySQL 8.0 与 RocketMQ 5.3.1 接入（2026-12-24）

用户确认引入第三方依赖后落地（均取自本地 m2 仓库，不联网下载）：
- `project-01` → [MysqlOrderStore](../../09-projects/project-01-order-system/code/order/infrastructure/MysqlOrderStore.java) + [schema.sql](../../09-projects/project-01-order-system/code/order/infrastructure/schema.sql)：`OrderStorePort` 的 InnoDB 实现（9 张表、CHECK 守恒约束、业务唯一键、单事务提交、条件更新、Outbox 幂等消费）。**本机 MySQL 8.0.45 实测通过**：崩溃回填回放、同键异参冲突、支付后不可取消、10 并发抢 8 件恰好 8 成功 2 失败、对账 0 差异、`locked=8/sold=2/available=0` 守恒。
- `project-02` → [SeckillMqDemo](../../09-projects/project-02-high-concurrency-order/code/seckill/SeckillMqDemo.java)：Outbox claim → 真实 RocketMQ 发送 → 新订阅消费 → 幂等确认。**本机 RocketMQ 5.3.1 实测通过**：`SEND_OK`、消费 1 条、重复确认返回 false。本地 NameServer(9876)/Broker(10911) 由 m2 的 `rocketmq-namesrv`/`rocketmq-broker` jar 临时起进程（用后已停止）。
- `scripts/run_examples.py` 升级：支持 `examples.json` 的 `jars` 字段（本地 m2 相对路径）加入 classpath；jar 缺失或服务不可达时输出 `SKIP` 并保留离线 PASS，不伪造结果。`scripts/examples.json` 129 条。
- 门禁：`validate_kb.py` 95 主题 / 0 planned / 129 示例；`run_examples.py` 129/129 通过（MQ 服务停止时 `SeckillMqDemo` 走 SKIP 降级，MySQL 可达时真实通过）。

## 并发专项与跨进程部署验证（2026-12-25）

推进上一轮列出的 5 项缺口中的 4 项（Redis/MySQL 集群压测仅做了单机真实 Redis）：
- `MysqlOrderStore.claimOutbox` 改为 **`SELECT ... FOR UPDATE SKIP LOCKED` + 同事务 UPDATE**；4 个独立连接并发领取 30 条 Outbox，**无重复、合计恰好 30 条**。
- 新增 `withDeadlockRetry`：MySQL **1213（死锁）/1205（锁等待超时）** 最多重试 3 次（20/40/80ms 退避），超过才抛错；`commitOrder`/`payOrder`/`cancelOrder` 全部接入。
- `claimIdempotency` 由「先 SELECT 再 INSERT」改为 **`INSERT IGNORE` + 回读判定**：跨进程验证暴露的真实缺陷（两进程同时抢同一幂等键会撞主键 500），修复后并发只会有 1 个 `ACQUIRED`，其余 `REPLAY/CONFLICT/IN_PROGRESS`。
- 新增 `MysqlOrderStoreConcurrencyTest`：SKIP LOCKED 领取、30 连接抢 10 件恰好 10 成功、锁等待 1205（约 1s）、并发支付/取消 1 赢家 1 STATE_CONFLICT、取消后库存守恒、对账 0 差异。
- 新增 `MultiProcessNode`：3 个独立 JVM（18081/18082/18083）共享同一 MySQL；跨进程并发同一幂等键 → `created=1 replayed=0 inProgress409=2`，收敛后三节点重放同一 `orderNo=ORD-5`；共享库 3 笔订单、`sku-mp` 守恒 10。
- 新增 `SeckillRealStackBenchmark`：真实 Redis Lua（本机 6379）压测——充足库存 500 → 2127.7 req/s（P50 2.85ms）；高竞争 20 → 总 2857.1 req/s、有效成单 571.4/s；对账 PASS。**DB 持久化仍为 SeckillStore 本地事务替身，未接真实 MySQL**。
- 门禁：`validate_kb.py` 132 示例；`run_examples.py` 132/132（需 `KB_DB_PASSWORD` 时 MySQL 示例真实通过，否则 SKIP 降级）。

## 项目二真实 MySQL 持久化（2026-12-25）

- 抽取 [SeckillStorePort](../../09-projects/project-02-high-concurrency-order/code/seckill/SeckillStorePort.java) 存储端口，`SeckillStore`（WAL 替身）与 `MysqlSeckillStore`（真实 MySQL）共用同一 `SeckillService`。
- 新增 [seckill_schema.sql](../../09-projects/project-02-high-concurrency-order/code/seckill/seckill_schema.sql)：7 张 InnoDB 表（`sk_activity` 库存守恒 CHECK、`sk_reservation` 唯一键 `(activity_id,user_id)`、`sk_orders`、`sk_flow` 唯一键 `(flow_type,biz_no)`、`sk_outbox`、`sk_reconcile`、`sk_audit`）。
- `MysqlSeckillStore`：条件更新 + 单事务 + `FOR UPDATE SKIP LOCKED` Outbox 领取 + MySQL 1213/1205 重试；口令来自 `KB_DB_PASSWORD`（无硬编码），默认库 `sk`。
- `SeckillMysqlTest`（本机 MySQL 8.0.45 实测通过）：预扣/重复/冲突/售罄、支付/取消、**20 线程抢 5 件恰好 5 成功 15 售罄**、重启新连接状态一致、Outbox 领取/确认、对账 0 差异。
- 门禁：`validate_kb.py` 135 示例；`run_examples.py` 135/135（有 `KB_DB_PASSWORD` 时 MySQL 示例真实通过；无口令时 SKIP 降级仍通过）。

## 项目二跨进程多实例（2026-12-25）

- 新增 [SeckillMultiProcessNode](../../09-projects/project-02-high-concurrency-order/code/seckill/SeckillMultiProcessNode.java)：3 个独立 JVM（18091/18092/18093）共享 MySQL `sk` + Redis。
- 实测：`MP-FLASH nodes=3 users=30 queuing=15 soldOut=15`；同用户跨节点只产生 1 条预扣；`MP-RECONCILE {"diffs":0,"fixed":0,"manual":0,"boundary":true}`。
- 修复两个跨进程并发真实缺陷：① `findOrInitReservation` 先 SELECT 再 INSERT 撞唯一键 → `INSERT IGNORE` + 回读；② `lockInDb` 在 REPEATABLE READ 快照下撞 `sk_orders` 唯一键 → `sk_flow` 唯一键 `INSERT IGNORE` 原子占位、占位失败方回读已建订单幂等返回；`nextSeq` 改用 `sk_seq` 自增表；单连接事务 `tx()` 加锁串行化。
- 门禁：`validate_kb.py` 136 示例；`run_examples.py` 136/136（有/无 `KB_DB_PASSWORD` 均通过）。

## Redis/MySQL 拓扑验证（2026-12-25）

- Redis 键统一改为 `{activityId}` hash tag（`stock`/`epoch`/`receipt`/`release` 同槽），Lua `RESERVE_LUA` 改用 `KEYS[3]` 作为 epoch 键、EVAL 传 3 个键——Cluster 模式下同槽原子执行。
- 新增 `RedisTopologyDemo`：**Sentinel**（`SENTINEL get-master-addr-by-name` → 127.0.0.1:6380 → 主节点 EVAL 语义通过）；**Cluster**（`cluster_state:ok`、`CLUSTER KEYSLOT` 同槽一致、MOVED 重定向路由后 EVAL 成功）。
- 新增 `MysqlReplicationDemo`：本机另起 3307 从库（`--initialize-insecure` + server-id=2）配置 `CHANGE REPLICATION SOURCE` → `Replica_IO_Running=Yes`/`Replica_SQL_Running=Yes`、`lag=0`；主库写入 `repl_demo.repl_probe` → 15s 内从库读到同一 token。
- 门禁：`validate_kb.py` 138 示例；`run_examples.py` 138/138（拓扑不可达时 SKIP 降级）。拓扑实例（从库/Sentinel/Cluster）验证后已停止，系统 MySQL80 与 Redis 6379 保留。

## Sentinel 故障切换与健康检查（2026-12-25）

- 新增 [SentinelStockStore](../../09-projects/project-02-high-concurrency-order/code/seckill/SentinelStockStore.java)：经 `SENTINEL get-master-addr-by-name` 解析主节点，命令失败（断连/READONLY）重新解析并重连（最多 3 次）。
- 新增 [RedisFailoverDemo](../../09-projects/project-02-high-concurrency-order/code/seckill/RedisFailoverDemo.java)：进程内起主 6380 / 从 6381 / 3 Sentinel（26380-26382, quorum=2）→ 预扣成功 → **杀主** → Sentinel 提升新主 6381 → 客户端自动重连 → 新主预扣成功且 `receipt` 已复制。
- `SeckillHttpServer` 新增 `GET /health`：DB + Redis 读探活（UP 200 / DOWN 503），端到端用例已加断言。
- 门禁：`validate_kb.py` 140 示例；`run_examples.py` 140/140（`RedisFailoverDemo` 真实执行故障切换；缺 redis-server/端口占用时 SKIP 降级）。

## 服务发现与拓扑吞吐对照（2026-12-25）

- 新增 `ServiceRegistry`（`/registry/register`、`/heartbeat`、`/deregister`、`GET /registry/nodes`；后台定时 `GET /health` 探测，连续失败摘除、恢复自动回 UP）+ `ServiceDiscoveryDemo`：实测「注册 2 节点 → 杀 A → 自动摘除只剩 B → 只打健康节点 10/10 成功 → A 重启恢复 2 节点 → B 主动下线」。
- 抽出 `ClusterStockStore`（hash tag 槽位路由 + MOVED 重定向）；CRC16 与真实 `CLUSTER KEYSLOT` 一致（`seckill:{42}:stock` → 8000）。
- 新增 `TopologyThroughputDemo`（8 并发 200 请求）：**单机 3333 req/s（P50 1.62ms / P95 3.22ms / P99 17.45ms）** vs **Cluster 2778 req/s（P50 2.04ms / P95 4.39ms / P99 18.95ms）**，两组 ok=200、other=0。
- 顺带修复既有 `ThreadBasicsDemo` 偶发竞态：`countDown()` 后线程可能尚未进入 `await`，直接断言 `TIMED_WAITING` 会失败 → 改为先自旋等到该状态再断言。
- 门禁：`validate_kb.py` 144 示例；`run_examples.py` 144/144（服务发现与故障切换在门禁中真实执行）。

## 注册中心高可用与网关集成（2026-12-25）

- `ServiceRegistry` 扩展：`setPeers` 对等同步（注册/下线异步转发，带 `X-Registry-Sync: 1` 头让对等端只写本地防环路）、`GET /registry/all`（含 DOWN 状态全量视图）。
- 新增 `RegistryHaDemo`：实测 `SYNC A via R1 -> R2 ok`、`SYNC B via R2 -> R1 ok`、`/registry/all` 两侧一致、`HA after R1 down: healthy=2 requests ok=4/4`、`AFTER-DEREGISTER nodes(R2)=[A]`。
- 新增 `SeckillGateway` + `GatewayDemo`：网关从 ServiceRegistry 轮询健康节点转发、后端失败换节点重试、网关层限流 429、`/gateway/stats`。实测：`GW-ROUTE {"routed":{"A":3,"B":3}}` → 杀 A 后 `{"routed":{"A":3,"B":7}}` → 限流 `ok=3 limited=5`。
- 门禁：`validate_kb.py` 147 示例；`run_examples.py` 147/147。

## 网关高可用与注册中心快照（2026-12-25）

- `ServiceRegistry` 增加 `setSnapshotFile(path)`：节点注册/下线写快照，构造时自动加载（注册中心重启不丢节点）。
- 新增 `GatewayHaDemo`：2 个无状态网关实例 + 2 个秒杀节点 + 1 个注册中心。实测 `GW-HA gw1={"routed":{"A":2,"B":2}} gw2={"routed":{"A":2,"B":2}}`、`GW1 down: gw2 requests ok=4/4`、`REGISTRY-SNAPSHOT restored nodes=[A, B]`。
- 说明：网关限流窗口在实例本地，多网关实例下为"每实例独立计数"，跨实例共享限流（Redis 令牌桶）未做。
- 门禁：`validate_kb.py` 148 示例；`run_examples.py` 148/148。

## 网关跨实例共享限流与注册中心 MySQL 持久化（2026-12-25）

- 新增 `RateLimiter` 接口 + `RedisTokenBucketRateLimiter`（Lua 令牌桶：`HMGET tokens/ts` → 按 `elapsed*limit/1000` 补充、上限 `limit`、`PEXPIRE 2000`）；`SeckillGateway` 可注入 `RateLimiter`（默认本地窗口），网关 `close()` 一并释放限流器。⚠️ Redis 3.0 不支持多字段 `HSET`，Lua 改为逐字段 `HSET` + `tostring`。
- `GatewaySharedRateLimitDemo`（真实 Redis 6379）：2 网关共用同一桶 key、limit=5/秒 → 跨两网关 12 请求 **全局 5 放行 7 个 429**（本地窗口会是 2×5=10）；1.2s 后令牌补充恢复放行。
- 新增 `RegistryNodeStore` 抽象（独立 `Entry` record 避免与 `ServiceRegistry` 循环依赖）+ `FileRegistryNodeStore` / `MysqlRegistryNodeStore`（`registry_node` 表）；`ServiceRegistry.setNodeStore(...)` 注入。
- `RegistryMysqlPersistDemo`（真实 MySQL 8.0.45）：`DB-AFTER-REGISTER nodes=2` → 下线 A `DB-AFTER-DEREGISTER nodes=1` → 重建注册中心 `RESTORED-FROM-MYSQL nodes=1`。
- 门禁：`validate_kb.py` 155 示例；`run_examples.py` 155/155（有 / 无 `KB_DB_PASSWORD` 均通过）。

## 网关按用户限流与注册中心 SSE 推送（2026-12-25）

- `RateLimiter` 增加 `allow(String key)`；`RedisTokenBucketRateLimiter` 以 `key:userId` 为独立桶；`SeckillGateway` 从请求体解析 `userId` 先按用户桶限流、再全局限流兜底。
- `GatewayPerUserRateLimitDemo`（真实 Redis 6379，2/秒/用户）：`PER-USER A: ok=2 limited=2 | B: ok=2 limited=2`（互不影响），1.2s 后 A 恢复放行。
- `ServiceRegistry` 新增加 `GET /registry/watch`（SSE）：首帧 SNAPSHOT，之后推 `REGISTER`/`DEREGISTER`/`HEALTH`（携带最新健康 `nodes`）；`probeAll` 健康状态翻转时也会推送。
- `RegistryWatchDemo`：全程不轮询，收到 `SNAPSHOT` → 2×`REGISTER` → `HEALTH`（nodes 不含 A）→ `DEREGISTER`。
- 门禁：`validate_kb.py` 157 示例；`run_examples.py` 157/157。

## 网关订阅缓存、断线重连与按 IP 限流（2026-12-25）

- 新增 `RegistryWatcher`：订阅注册中心 SSE，解析 `nodes` 整体替换本地缓存；断线自动重连（100ms 起退避，上限 2s），记录重连次数。
- `SeckillGateway.setWatcher(watcher)` 优先读订阅缓存（未就绪回退 `registry.healthyNodes()`）；`setRateLimitPerIp(n)` 启用按 IP 限流（`X-Forwarded-For` 优先）。
- 修一处偏移错误：解析 `"id":"` 的起点应为 `i+6`（之前写成 `i+7`），离线自检即暴露。
- 修一处阈值错误：按 IP 限流最初复用了全局阈值（100000/秒）→ 改为 `allow("ip:"+ip, rateLimitPerIp)` 使用独立阈值。
- `GatewaySubscribeAndIpLimitDemo` 实测：`WATCHER snapshot nodes=2` → 网关凭缓存 200 → 注册 C 缓存 3 → 注册中心关闭后重连 `+1` → `IP-LIMIT 10.0.0.1 ok=2 limited=2 | 10.0.0.2 allowed`。
- 门禁：`validate_kb.py` 159 示例；`run_examples.py` 159/159。

## 按接口维度限流与门禁超时（2026-12-25）

- `SeckillGateway` 增加 `setRateLimitPerPath(n)` 与 `setPathLimit(path, n)`；路径归一化（去 query、去尾斜杠）防绕过；限流顺序 = 按接口 → 按用户 → 按 IP → 全局。
- `RateLimiter` 增加 `allow(key, limitPerSecond)`；`RedisTokenBucketRateLimiter` 按该阈值建桶（跨网关实例共享，每接口/每 IP 各自阈值）。
- `GatewayPerPathRateLimitDemo` 实测：`PATH-LIMIT /seckill/reserve ok=3 limited=5`、`PATH-NORMALIZE query/slash same bucket -> 429`、`PATH-REPLENISHED after 1.2s ok=3`。
- `run_examples.py` 支持 `timeout_seconds`（`RedisFailoverDemo` 设 120s）：此前该示例在门禁 30s 超时被强杀且子进程 redis-server 残留占端口，导致下一次运行 SKIP；已清理残留并重跑真实通过（`FAILOVER new master=127.0.0.1:6381`）。
- 门禁：`validate_kb.py` 160 示例；`run_examples.py` 160/160。

## 按活动限流与缓存严格一致性（2026-12-25）

- `SeckillGateway.setRateLimitPerActivity(n)` + `setActivityLimit(activityId, n)`；限流顺序：接口 → 活动 → 用户 → IP → 全局。
- `setStrictConsistency(true)`：路由前比对订阅缓存与注册中心健康列表，不一致以注册中心为准并计入 `cacheMismatches`（`/gateway/stats` 输出）。
- `GatewayActivityLimitAndConsistencyDemo` 实测：`ACTIVITY-LIMIT 500 -> ok=2 limited=2 | 501 ok=4`；`CONSISTENCY strict=off cacheMismatches=0` → `strict=on cacheMismatches=3`。
- 修一处阻塞：`RegistryWatcher.close()` 调 `HttpURLConnection.disconnect()` / `InputStream.close()` 在 chunked 流上阻塞到服务端结束响应（把 1.8s 用例拖到 31s 触发门禁 30s 超时）→ 改为 500ms 短读超时循环 + `running` 标志；`ServiceRegistry.close()` 也加 `closed` 标志唤醒 watch 等待。
- 门禁：`validate_kb.py` 161 示例；`run_examples.py` 161/161。

## 审查问题修复：文档一致性 / 限流安全边界 / 验证口径（2026-12-28）

按用户指出的 5 个问题逐项修复：
1. **项目二架构文档落后** → 重写 `02-architecture/architecture.md`：明确「已实现的架构 / 真实验证过的能力 / 仍未完成」三段，附代码路径与实测摘要，删除过时的「仅验证单进程规则」陈述。
2. **README 与总索引状态不一致** → 统一四级状态定义 `implemented / tested / verified / planned`（`09-projects/README.md` 顶部 + 项目二 README 状态表），跨进程、拓扑等标为 verified 并给证据文件名。
3. **本地限流器无界内存增长** → `SeckillGateway` 本地窗口加 TTL（60s）清理 + 容量上限（50_000，超限降级放行），`localWindows` 进 `/gateway/stats`；注释明确本地限流仅教学/单机，跨实例用 Redis 令牌桶。
4. **用户身份 / IP 来源不可信** → 身份优先 `X-Authenticated-User`，`setRequireAuthenticatedUser(true)` 时缺认证头 401；`X-Forwarded-For` 仅在 `setTrustedProxies(...)` 命中远端地址时才解析（从右往左取首个非代理地址），默认不信任；`untrustedForwarded`/`missingAuthUser` 进 stats。
5. **CI 绿色 ≠ 真实集成都跑过** → `run_examples.py` 拆分为 `PASS / SKIP / FAIL` 独立统计：`SUMMARY examples=162 PASS=149 SKIP=13 FAIL=0`（有 `KB_DB_PASSWORD`）与 `PASS=143 SKIP=19 FAIL=0`（无口令）；新增 `--strict`（任何 SKIP 视为失败）。

顺带修复：`GatewaySubscribeAndIpLimitDemo` 依赖 XFF，默认不信任后改为显式 `setTrustedProxies("127.0.0.1")`；新增 `GatewaySecurityBoundaryDemo`（认证 401/200、伪造 IP 不换桶、可信代理才解析、窗口 TTL 清理 2000→1）。

## 第二轮深度审查修复（2026-12-28）

- **P02-002 取消后 Redis 释放缺口**：`Order.releaseState` 状态机 `NONE → DB_RELEASE_COMMITTED → REDIS_RELEASE_PENDING → REDIS_RELEASED`；`recover()` 补扫 `redisReleasePending` 订单按稳定 release id 幂等重试；`reconcile()` 新增 `REDIS_RELEASE_PENDING` 差异（不凭 DB 流水判定 Redis 已归还）。`CancelOutboxConsistencyDemo`：归还失败 → pending；恢复后 available 3→5 且幂等。
- **P02-003 支付/取消与 Outbox 双写窗口**：`payWithEvent` / `cancelWithEvent` 在 MySQL 同一事务写状态+库存+流水+Outbox（`INSERT IGNORE` 幂等）；WAL 路径 `addOutboxLocked` 持同一把锁。
- **P02-004 限流短路**：`handleReserve` 按 接口→活动→用户→IP→全局 顺序短路，前序拒绝不再消耗后续桶（`GatewayDimensionShortCircuitDemo`）。
- **P02-005 Redis 限流 fail-open**：`RedisTokenBucketRateLimiter.setFailurePolicy(ALLOW|DENY|FALLBACK_LOCAL)`，默认 `DENY`（fail-closed），降级本地窗口可配。
- **P01-001 HTTP 身份可伪造**：`OrderHttpServer` 新增 `IdentityMode.TEST_HEADER/TRUSTED_PRINCIPAL`（默认测试注入并明确标注非生产认证）；`resolvePrincipal` 在 TRUSTED_PRINCIPAL 下只认 `X-Authenticated-User`，缺省 401。
- **P01-002 内部管理端点无鉴权**：`/api/internal/**` 增加 `setInternalToken`（未配置仅允许回环）；缺令牌 403。
- **P01-003 项目一架构文档**：重写区分 `WalOrderStore`（本地单进程教学）与 `MysqlOrderStore`（真实 InnoDB 并发），保留 WAL 持久性边界四等级，补认证边界图。
- **P03-002 Worker 旧时间判租约**：`TaskWorker` 引入可注入 `TimeSource`，`pollOnce()` 提交时重新取时间；租约过期提交被拒（main 中有可控时钟对照）。
- **P03-003 TaskSpec 退避校验**：`retryBackoffMs < 0` 拒绝，0 表示立即重试。
- **KB-001 缺 jar 直接跳过**：`run_examples.py` 缺 jar 时先无 jar 编译+运行示例自带离线校验，跑出标记才记 SKIP，编译不过/无标记记 FAIL。
- **KB-002 规则契约未进 CI**：`.github/workflows/knowledge-base.yml` 增加 `test_rule_contracts.py` 步骤。
- **P2 学习文档**：`01-java-core/collections/java-hashmap.md` 补「容量 < 64 时优先扩容而非立即树化」。
- 门禁：`validate_kb.py` 164 示例；`run_examples.py` `SUMMARY examples=164 PASS=151 SKIP=13 FAIL=0`（KB_DB_PASSWORD）。

## 项目三真实 MySQL 行锁抢占（2026-12-28）

- 新增 `TaskSchedulerApi`（调度器端口，WAL 与 MySQL 实现共享）、`MysqlTaskScheduler`（InnoDB：`FOR UPDATE SKIP LOCKED` 抢占 + fencing 条件更新 + 1213/1205 重试）、`task_schema.sql`（`task_spec`/`task_audit` + `idx_task_claimable`/`idx_task_lease`）、`MysqlTaskSchedulerTest`；默认库 `task_kb`（与 `order_kb`/`sk` 隔离）。
- 实测（本机 MySQL 8.0，`KB_DB_PASSWORD`）：20 个独立连接并发 claim 20 个任务 → 各拿 1 个、无重复；旧 token / 过期租约提交被拒；重试退避 + DEAD；取消；过期租约恢复；重开连接后状态仍在。
- ⚠️ **踩坑（SKIP LOCKED + filesort）**：抢占 SQL 若写成 `OR` 条件 + `ORDER BY next_run_at_ms, task_id`（或 ORDER BY 含非索引列）会触发 filesort，`FOR UPDATE` 先把所有匹配行锁住，并发 `SKIP LOCKED` 全被跳过——实测 20 并发只成功 4 个；改为按状态拆 3 个索引范围查询、`ORDER BY` 只用索引列后 20/20。
- ⚠️ **门禁逐文件编译**：`run_examples.py` 每个示例单独 `javac` 一个文件，只用此前已编译的类 → 端口接口必须排在实现之前，且接口 `main` 不能引用实现（否则循环依赖）；`MysqlTaskScheduler` 需在清单声明 MySQL jar 才能在门禁里真实执行。
- 门禁：`validate_kb.py` 167 示例；`run_examples.py` `SUMMARY examples=167 PASS=154 SKIP=13 FAIL=0`。

## 配置治理项目审查修复（2026-12-28，CFG-001～013）

- **CFG-001 WAL 失败污染内存**：`ConfigStore` 改为「先写 WAL 成功、再改内存/审计」；WAL 不可写时 create/publish/rollback 抛错且内存版本/值/审计不变（`ConfigSafetyRegressionTest.walFailureKeepsMemoryUnchanged`）。
- **CFG-002 重放丢审计**：`replayLine` 重建 `AuditEntry`（CREATE/PUBLISH/ROLLBACK 带 from/to/operator/comment/atMs）。
- **CFG-003 JSON 假校验**：`ConfigModels` 加递归下降 JSON 语法校验（拒绝 `{invalid}`、`{"a":}`、尾逗号、未闭合字符串、`01` 前导零）。
- **CFG-004 HTTP 无认证/操作者可伪造**：写操作要求 `X-Admin-Token`（未配置令牌则 401）；审计 operator 取 `X-Operator` 头，请求体 operator 仅兜底并标注 `(claimed)`。
- **CFG-005 请求体无上限**：`MAX_BODY_BYTES=64KiB`，`readNBytes(MAX+1)` 超限 413。
- **CFG-006 客户端非线程安全**：`ConcurrentHashMap` / `CopyOnWriteArrayList` + refresh 串行化；8 线程并发只回调 1 次、缓存不丢。
- **CFG-007 `lastSyncVersion` 不更新**：拉取到更高版本时单调推进。
- **CFG-008 特殊字符破坏**：WAL 字段 base64 编码，制表符/换行/中文重放原样。
- **CFG-009 暴露可变内部对象**：`get()` 返回 `snapshot()` 防御性拷贝。
- **CFG-011 实施阶段文档模板化**：重写 phase-01～05 为真实配置中心实施过程。
- **CFG-012/013 部分写入与残缺尾记录**：循环写完整 `ByteBuffer`（写 0 抛错）；启动时截断最后半行并继续。
- 新增 `ConfigSafetyRegressionTest`（登记示例 167→168），`ConfigHttpServer` 补 401/413/operator 断言。

## 知识文档准确性修正（JVM-001～003、CON-001～003、DB-001～002、REDIS-001～004、SPRING-001～002、MQ-001～002、DIST-001～002）

- JVM 内存：区分方法区（规范）与元空间（HotSpot 实现）；静态字段与堆里的 `Class` 镜像关联，不是「都在元空间」。
- GC：Minor/Major/Full 是术语非规范，范围随收集器不同；`MaxGCPauseMillis` 是软目标，过小导致单次回收不充分/更多 GC，不是简单「回收不充分」。
- JMM：`final` 安全初始化要求 `this` 在构造期不逸出。
- CHM：`computeIfAbsent` 回调递归更新同一 map → 未定义行为，常见 `IllegalStateException("Recursive update")`/CME，不一定是死锁。
- CompletableFuture：commonPool 并行度默认 `availableProcessors()-1`（处理器为 1 时取 1），可被 `java.util.concurrent.ForkJoinPool.common.parallelism` 覆盖。
- MySQL 索引：范围查询后的列不能用于索引定位，但可能有 ICP/排序等用途，需看 `EXPLAIN`。
- MySQL 锁：RR 加锁范围取决于索引/条件/是否命中/执行计划（唯一等值命中→记录锁，未命中→间隙锁，范围→临键锁，无索引→大量行锁）。
- Redis 持久化：`appendonly yes` 时只用 AOF 恢复（混合持久化先读 AOF 里的 RDB 前缀再重放增量）；`appendfsync always` 成功 fsync 也不能保证绝对不丢。
- Redis HLL：12KB 是稠密表示空间，小基数用稀疏表示。
- Redis Sentinel：`quorum`（判客观下线）与故障转移领导者选举（需多数派授权）是两个门槛。
- Spring AOP：JDK 代理只拦接口 public 方法；CGLIB/Spring 6 类代理可拦 protected/包级方法，private/static/final 不生效。
- Spring 事务：`NESTED` 依赖数据库 savepoint 支持。
- RabbitMQ：prefetch 是 per-channel（非队列/全局）；重入队不保证回到队列头部。
- RocketMQ：新旧 SDK（remoting 4.x vs gRPC 5.x）的重试配置与消费结果类型要按具体 artifact/版本区分。
- 幂等：独立 claim 事务与「幂等记录+业务同事务」是两种可选设计，不是「必要条件」；同事务需业务可重入 + 唯一键兜底。
- Kafka Rebalance：不是整个消费组 STW，只有被撤销/新分配的分区暂停；eager 与 cooperative sticky 行为不同。

**审查清单缺口（如实）**：本轮清单合计 49 项，但正文只描述了 46 项——`CFG-010`、`CON-004`、`DBK-003` 三个编号无对应问题描述，无法据此修复，已在回复中标注待确认。

## 第三轮审查修复（2026-12-28，DIST-003～008、DB-003～005、SPRING-003、MYBATIS-001～002、DOC 系列、P02-002 真实验收）

- **DIST-003 脑裂模型**：`HighAvailabilityDemo` 的 `shouldSplitBrain(int,int,int)` 改为显式节点集合 + `hasMajority`/`dualPrimaryRisk`/`validPartition`（N=3 `{A,B}`/`{C}` 只有前者多数；N=5 `{A,B}`/`{C,D,E}` 只有后者多数；互斥分区不会双主；无多数派不能写）+ `FencedNode` 旧 epoch 写入被拒。`dist-ha.md` 同步修正（多数派 = N/2+1、epoch/term 拒绝旧主写）。
- **DIST-004 重试预算**：`retryBudget` 改为 `total = attempts×attemptTimeout + (attempts-1)×backoff`，超调用方预算返回 `allowed=false`（拒绝策略）而不是 `min(...)` 的假合法值；含溢出保护与参数校验（负数/0 次拒绝）。
- **DIST-005**：`dist-ha.md` 修正 `W+R>N` 只是「读写集合有交集」的前提，还需版本号/最新副本选择/读修复才是能读到最新。
- **DIST-006 熔断并发**：`CircuitBreakerDemo` 的 `allow`/`record` 加 `synchronized`，新增 16 线程竞态 HALF_OPEN 试探上限=2 断言；`dist-breaker.md` 说明单进程模拟与并发保护。
- **DIST-007**：`dist-discovery.md` 区分 TTL 过期（TTL 级滞后）、主动健康检查（探测间隔×N）、客户端缓存（stale/下线滞后）与优雅下线（先摘流再停服）。
- **DIST-008**：`dist-limit.md` 区分全局限额（共享令牌桶）与单实例限额（本地限流 × 实例数会放大），公式 `单实例 = ceil(全局目标/实例数)`。
- **DB-003**：`mysql-mvcc.md` 区分快照读（ReadView）与当前读（间隙锁/临键锁），不再把 RR 幻读防护笼统写成 MVCC+间隙锁。
- **DB-004**：`db-jdbc.md` 明确 PreparedStatement 核心是参数化防注入；「解析一次/复用执行计划」取决于驱动是否走服务端预编译（MySQL 需 `useServerPrepStmts=true`）。
- **DB-005**：`mysql-optimize.md` 深分页扫描成本为简化模型，实际看索引/过滤/执行计划与 `EXPLAIN ANALYZE`。
- **SPRING-003**：`boot-config.md` 补全 Spring Boot 3 外部化配置优先级（测试属性/命令行/JSON/JNDI/系统属性/环境变量/profile/default/Config Data）。
- **MYBATIS-001/002**：移除 MyBatis 文档中把 `@BatchSize` 当 MyBatis 通用解法的说法（那是 Hibernate 的）；一级缓存放回 `SqlSession` 的 `Executor` 本地缓存并说明缓存键。
- **DOC 系列**：项目一需求/API/数据库设计状态按能力拆分（WAL/MySQL/multi-JVM/Redis/MQ 各自状态）；项目二需求文档同步已 verified 项；项目三复盘修正「MySQL 行锁抢占未实现」为已 verified；配置治理业务规则、phase-01～05 全部重写为配置中心专属；三个主项目 phase-01～05 与业务规则去模板化。
- **P02-002 状态口径（修正）**：新增 `MysqlCancelReleaseRecoveryTest`（真实 MySQL + 真实 Redis），但**不标 verified**：
  - 取消后 Redis 释放恢复代码：implemented；测试代码：implemented；
  - 单线程恢复路径：待真实环境复验；并发恢复者竞争：本轮已补有效覆盖（并发前独立准备 pending 订单 + 断言 `released == 1`、Redis 只 +1），待复验；完整验收：pending。
  - 原因：CI 无 MySQL/Redis 时该示例 SKIP；本地真实环境执行通过但证据未纳入 CI；测试此前 `skipReset=false` 会清空 sk 库、并发段无待恢复记录（已改为 `skipReset=true` + 唯一 activityId + 并发前独立 pending 订单）。
  - 附带修 `SeckillService.recover()` 计数：`released` 只在 `r > 0`（实际归还）时 +1，幂等返回 0 不计。

**CFG-001/002/009/012 等配置项**上一轮（`0e4d42f`）已修复并验证，本轮复核确认已生效（WAL 先写后改内存、审计重放、`snapshot()`、残缺尾记录、base64 编码、严格 JSON、HTTP 鉴权/上限/operator、并发客户端）。

## 配置治理第四轮修复（2026-12-28：create 快照 / WAL fail-stop / operator 不可信 / 严格 JSON / 按 key 同步版本 / listener 隔离）

- `ConfigStore.create()` 返回 `snapshot()`（此前返回内部可变对象，调用方可绕过版本控制/审计/WAL）。
- **WAL 持久化结果不确定**：写入部分字节或 `force()` 失败后置 `walBroken=true`（`walBroken()` 可查），后续 `create/publish/rollback` 直接拒绝（fail-stop，需重启重放修复）。
- `ConfigHttpServer` 请求体解析改为严格 JSON 对象（`parseJsonObject`，支持 `\" \\ \/ \b \f \n \r \t` 与四位十六进制转义；畸形/嵌套/未闭合/非法转义 → 400 `INVALID_JSON`），移除正则 `parseFlatJson`。
- **operator 仍不可信（如实）**：`X-Operator` 只是请求头，持有 `X-Admin-Token` 的调用者可伪造；代码与文档均标注为已知边界（可信代理 + 重注入 + ACL 才算可信，真实认证层 planned）。
- `ConfigClient.lastSyncVersion` 改为按 key：`lastSyncVersion(key)` + `lastSyncVersions()`（不同 key 版本独立，不混成全局游标）。
- `ConfigClient` 订阅回调异常隔离：单个 listener 抛异常被捕获并计入 `listenerFailures()`，不影响其他订阅者。
- `ConfigModels` JSON 校验遵循 RFC 8259 字符范围：空白仅 ` ` `\t` `\n` `\r`，数字仅 ASCII 0-9，`\u` 转义仅 ASCII 十六进制（拒绝 NBSP / 阿拉伯-印度数字）。
- `ConfigSafetyRegressionTest` 新增：`walBrokenFailStop`、`createSnapshotIsolation`、`strictJsonUnicodeRejects`、`listenerFailureIsolated`；`ConfigHttpServer` 新增畸形 JSON 400、转义值还原、operator 伪造演示。

## 项目三 MySQL 调度器第五轮修复（2026-12-28）

- **测试不再清空共享库**：`MysqlTaskScheduler` 构造器**无副作用**（移除 `skipReset` 隐式 `resetData()`）；新增 `deleteTask(id)` / `deleteTasksWithPrefix(prefix)` 定向清理；保留显式 `resetData()` 仅用于专属测试库（`task_kb_test` 库名含 `test` 时测试才清空）。
- **端口打通**：`TaskWorker` / `TaskHttpServer` 依赖改为 `TaskSchedulerApi`（WAL 或 MySQL 调度器都可直接驱动）；`MysqlTaskSchedulerTest` 新增「TaskWorker 直接驱动 MySQL 调度器执行任务」断言。
- **并发注册竞态**：`register()` 改为直接 INSERT + 唯一键冲突（1062）回滚后重新读取比较 spec；新增 8 独立连接同 spec 幂等 / 异 spec 恰好 1 成功其余冲突测试。
- **事务重试覆盖**：`loadTask` 改为抛 `SQLException`（事务内 1213/1205 可被 `tx()` 识别重试），事务外提供 `loadTaskWrapped`；`tx()` 增加 RuntimeException 分支 rollback，明确只对 1213/1205 重试。
- **recoverExpired 并发与批量**：新增 `MAX_RECOVER_BATCH=100` 批量上限（`ORDER BY lease_deadline_ms LIMIT ? FOR UPDATE SKIP LOCKED`），返回实际恢复数；测试覆盖两恢复者并发（合计恰好 n 条、不重复不遗漏）+ 超上限分批恢复 + 恢复后可重新 claim。
- **并发异常不再被吞**：`MysqlTaskSchedulerTest` 并发线程用同步列表收集 Throwable，断言失败时输出完整原因。
- **Fencing 边界**：文档明确 `lease_token` 只阻止旧 Worker 提交状态，不阻止外部副作用（发消息/下游调用）；真实 handler 需业务幂等键/下游 fencing/Outbox。

## 不证明什么

上述交付证明：项目一在真实 MySQL 8.0 上具备事务/条件更新/`SKIP LOCKED` 领取/死锁重试/多连接与跨进程幂等正确性；项目二已具备真实 MySQL 8.0 持久化、真实 RocketMQ 投递与消费幂等、真实 Redis Lua 压测数据、跨进程多实例并发正确性、Redis Cluster/Sentinel 路由、MySQL 主从复制、Sentinel 自动故障切换与客户端重连、`/health` 健康检查、服务注册中心与健康驱动摘除/恢复、单机 vs Cluster 吞吐对照、注册中心多实例高可用（peer 同步）、网关层集成（路由/重试/限流）、网关多实例高可用、注册中心快照与 MySQL 持久化、网关跨实例共享限流（Redis 令牌桶）、网关按用户粒度限流、注册中心 SSE 变更推送、网关订阅缓存与断线重连、按 IP 维度限流、按接口维度限流（路径归一化）、按活动 id 维度限流、订阅缓存与注册中心严格一致性校验、身份/IP 可信来源约束与本地窗口内存治理。**仍未验证**：限流桶按任意业务 key 配置化、真实认证授权层。个人进度全 not-started/L0，仍需独立练习与原理验收。
