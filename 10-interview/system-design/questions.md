# 订单系统设计面试题

[返回本专题](README.md)。在仓库根目录用 `python -B scripts/run_examples.py` 编译并运行登记示例。项目 01 已有本地 HTTP/WAL，履约与跨组件部署不在这些示例内；项目 02 仍是单进程规则 Demo，下面的跨组件流程是设计题，不是交付声明。

## 1. 从下单到支付或取消，哪些事实决定能不能推进订单？

- **原理追问**：沿「提交下单 → 预扣/锁定 → 等待支付 → 支付确认或取消释放」标出事实的写入者。订单记录负责状态和应付金额，库存账本与订单关联的预扣明细负责库存归属，支付结果以支付渠道或支付模块的可查询凭据为准。Redis 可售量是视图，MQ 只传递事实。项目 01 可用一个本地事务记录订单、预扣及库存流水；项目 02 的拆分方案需要 `CREATING` 等中间态，库存落锁明确后才进入 `WAIT_PAY`。参见[预扣状态、恢复与重建](../../07-distributed-system/system-design/dist-design.md)和[项目 02 架构](../../09-projects/project-02-high-concurrency-order/02-architecture/architecture.md)。
- **故障场景**：库存确认调用超时，不能假定已锁或未锁；订单保留 `CREATING`，按 `reservationNo` 回查。进入 `WAIT_PAY` 后支付、取消抢同一状态迁移；若取消先赢但后来确认渠道已收款，应按退款/人工处理流程收敛，不把已取消订单直接变成已支付。
- **动手验证**：用项目 01 的 [OrderApplication.java](../../09-projects/project-01-order-system/code/order/application/OrderApplication.java) 核对首单按服务端单价计价、相同请求回放原单、支付取消竞争只有一个赢家且对账无差异。该自测使用不写盘的 `WalOrderStore(null)`，不含真实支付或项目 02 的 `CREATING` 协议。

## 2. Redis 已预扣但进程在回写前中断，怎么恢复到明确状态？

- **原理追问**：设计为先按稳定 `reservationNo` 持久化请求指纹与 `INIT` 意图，再在 Redis 同一次原子操作中校验 epoch、预扣并写 receipt。拿到有效 receipt 后，条件推进 `RESERVED`，与后续事件的 Outbox 同一 DB 事务提交；Redis 和 DB 并没有共同的本地事务。参见[预扣状态、恢复与重建](../../07-distributed-system/system-design/dist-design.md)和[仓库登记的预扣宕机边界](../../09-projects/legacy-review.md#3-redis-成功后尚无-db-记录的宕机窗口)。
- **故障场景**：`INIT` 已落库且能确认未扣，才按原键继续或超期结束，无需归还；receipt 已有效但 DB 仍为 `INIT`，用条件状态迁移选定继续推进或补偿，不能同时走两条路径；补偿选定后按稳定动作号归还一次；`RESERVED` 已提交但未发消息，由持久事件或扫描继续。若 Redis 不可达、receipt 可能丢失或代次不符，保留待对账状态，不把「查不到」当作「未扣」或直接回补。
- **动手验证**：在 [ReservationDemo.java](../../09-projects/project-02-high-concurrency-order/code/ReservationDemo.java) 核对重复预扣、确认、回滚后，两个可用计数均为 7、DB 锁定计数为 3。示例的 `INTENT`、Redis 与 DB 都只在内存，没有 receipt、epoch 或宕机恢复。独立练习（未提供实现）：用可控替身在意图提交前后、receipt 写入后、状态回写后分别中断并重放；校验无意图不扣减，同一 `reservationNo` 的预扣和归还各至多生效一次，证据不足时不改库存。

## 3. 在线库存总量对不上，何时只告警，何时可以重建？

- **原理追问**：在线汇总只看趋势，不同存储的瞬时读数不是同一快照；宽限期减少误报，不能证明一致。逐笔按 `reservationNo`、订单号、动作号关联归属和流水；冻结该活动的写入口，挡住旧 epoch 的消费者、补偿及其他写入者，待在途收敛并记录对齐的读取水位后，才能核对同一口径下 `total = redis_available + reserved + db_locked + db_sold`。这里的 `reserved` 是已预扣但未转为 DB 锁定的数量，四段不得重叠。参见[预扣状态、恢复与重建](../../07-distributed-system/system-design/dist-design.md)和[仓库对账边界](../../09-projects/legacy-review.md#4-对账与重建)。
- **故障场景**：扫描读到旧 Redis 余量和新 DB 锁定量，直接覆盖 Redis 反而会引入新差异。先输出只读差异并复核逐笔证据；确需重建时，从权威事实构建新视图、比对并在校验后切换，留下水位、结果与审计记录，再恢复写入。
- **动手验证**：在 [SystemDesignDemo.java](../../07-distributed-system/examples/SystemDesignDemo.java) 核对按预扣记录重算的可用量等于增量结果，并在 [WalOrderStore.java](../../09-projects/project-01-order-system/code/order/infrastructure/WalOrderStore.java) 核对 WAL 重放、支付后的逐笔差异列表为空。两者分别是内存顺序模型和单机锁下的本地校验；空差异列表只覆盖已实现的检查，不证明能发现多余流水或数量错误。可另写固定快照测试（未提供实现）：总量相同但一单缺流水、另一单多一条同量流水，逐笔应能报差异；水位未对齐时不得切换视图。

## 4. 如何做容量验收，避免把大量库存拒绝误判成吞吐提高？

- **原理追问**：按 HTTP 总请求、实际新成单、回放、缺货、过载拒绝和超时分别统计，同时观察尾延迟、排队时间、存储等待与异步积压。固定环境、请求分布和库存，先测正常、热点和回放对照，再用有界负载找同时满足尾延迟、有效成单和对账要求的容量。参见[TraceId、指标与压测证据](../../08-engineering/observability/eng-observe.md)和[容量、限流与背压](../../07-distributed-system/rate-limiting/dist-limit.md)。
- **故障场景**：热门活动的下单积压占光工作队列，而支付确认和取消继续等待。为关键用例保留处理容量，对新下单早拒绝或要求上游降速，区分过载、业务缺货与已受理；只有请求事实可恢复时才给出已受理结果，拒绝不能被统计为成单。
- **动手验证**：在 [OrderBenchmarkRunner.java](../../09-projects/project-01-order-system/code/order/app/OrderBenchmarkRunner.java) 核对默认烟雾用例对 40 个正式请求的断言（不含预热）：均为 201、对账通过。再用[本地基准报告](../../09-projects/project-01-order-system/06-reports/benchmark-report.md)对比总请求速率与有效成单速率；统一脚本不运行完整基准。在 [ThreadPoolDemo.java](../../03-concurrency/examples/ThreadPoolDemo.java) 核对两个在途任务加一个排队任务时，第 4 个任务明确被拒，释放后已接收的三个都完成。前者是单机 HTTP/WAL，后者是线程池自测，都不能证明跨组件生产容量或 HTTP 层的过载响应。

## 5. 什么时候从模块化单体拆成服务，怎样做可回退的迁移？

- **原理追问**：先在单体内用领域规则、用例和存储端口划定活动/预扣、订单、库存的读写边界；本地事务能覆盖的约束不要为了拆分变成远程协调。只有可观测的独立扩缩容、故障隔离或交付需求能抵消延迟、数据一致性和运维成本时，再明确各服务的数据所有者与接口/事件契约。参见[领域规则与用例编排](../../08-engineering/ddd/eng-ddd.md)和[项目 02 架构](../../09-projects/project-02-high-concurrency-order/02-architecture/architecture.md)。
- **故障场景**：灰度期的旧模块和新服务都能写库存，回滚流量也不能撤销已提交的业务事实。先做只读对照，切写前确定单一写入者、兼容契约及可回退条件；出现差异先停切换，回退后仍能查到已提交的事实，不能让两条路径各扣一次。
- **动手验证**：在 [DddDemo.java](../../08-engineering/examples/DddDemo.java) 核对领域拒绝空单、提交用例保存 `SUBMITTED` 并记录一条带原订单号与应付金额的 `OrderSubmitted`；该示例只有内存仓储与记录型发布器。独立练习（未提供实现）：用两个本地适配器跑同一组契约用例，模拟切换与回退，断言同一命令只产生一条业务事实，且切换前已提交结果在切回后仍可按业务键查询。
