# 分布式系统面试题

[返回本专题](README.md)。先独立回答，再用合格要点和断言自查。在仓库根目录用 `python -B scripts/run_examples.py` 编译并运行登记示例；示例通过不等于跨进程协议通过。

## 1. 请求超时后重发，服务端如何区分回放、冲突和待恢复？

- **原理追问**：按调用方与业务请求号确定幂等键，按规范化业务参数确定指纹。同键不同参先判冲突；同参且已成功回放原结果；同参且 `CLAIMED` 未到期返回处理中。唯一键、业务变更与成功结果可以同一本地事务提交；独立短事务 claim 能表达处理中，但需要恢复结果未回写的中间态。参见[事务性幂等与请求指纹](../../07-distributed-system/idempotency/dist-idempotency.md)和[仓库对幂等事务边界的说明](../../09-projects/legacy-review.md#1-幂等不是必须独立事务)。
- **故障场景**：订单已提交，调用方超时且幂等表未标成功。租约到期只触发核查：按业务唯一键查询，校验请求内容与既有结果后回填原单；确认未提交且原执行者不能再提交时才允许重试。遇到唯一键冲突也要在失败事务回滚后核对，不能一律当成功。
- **动手验证**：在 [IdempotencyDemo.java](../../07-distributed-system/examples/IdempotencyDemo.java) 核对 `REPLAY` 不增加执行次数、同键改数量为 `CONFLICT`、未过期为 `IN_PROGRESS`、到期为 `NEEDS_RECOVERY`；模拟已有订单则 `BACKFILLED` 并取回原订单号。这是内存顺序模拟，不验证数据库唯一索引竞争、事务隔离或旧执行者隔离。

## 2. Outbox 的消息发出后、状态确认前宕机，为什么还能重投？

- **原理追问**：业务变更与 `PENDING` 事件同一本地事务提交；发布器在短事务内领取并登记租约与本次领取标识，事务外发送，确认时再检查 `CLAIMED` 和本次领取标识。`afterCommit` 回调不等于可靠投递，`PUBLISHED` 也不等于消费者已生效。参见 [Outbox、补偿与对账](../../07-distributed-system/consistency/dist-consistency.md)。
- **故障场景**：发送已成功但未确认，租约到期可重新领取并投递同一 `eventId`，因此按至少一次而非恰好一次设计；旧领取者不能确认新领取者的任务。消费端把去重记录与业务变更同事务提交，提交后再 ACK；重复投递不应重复生效。重试耗尽的事件要告警核查，不能悄悄丢弃。
- **动手验证**：在 [ConsistencyDemo.java](../../07-distributed-system/examples/ConsistencyDemo.java) 核对租约内不能二次领取、到期由新 owner 领取、旧 owner 确认失败；消费同一 `eventId` 两次只有一条处理记录。示例的旧 owner 在不同 owner 接管后才被拒，未验证单纯过期、同一 worker 再领取或数据库锁、真实 MQ ACK、消费事务原子性。

## 3. 租约到期时旧持有者仍在运行，为什么校验解锁 token 还不够？

- **原理追问**：owner token 用来原子校验续租和释放，不决定写入新旧。fencing token 按获取顺序单调增加，受保护资源必须原子比较并记录已接受的代次，同时提交业务写入；只在调用前检查一次锁并不能保护提交。参见 [Redis 锁、租约与 fencing](../../07-distributed-system/distributed-lock/dist-lock.md)。
- **故障场景**：A 停顿超过租期，B 接管并提交后，A 又继续写。A 不得删除 B 的锁，也不得覆盖 B 的结果；拒绝旧写依赖下游看见更高代次，不是 TTL 自动取消 A。若要求接管后立即拒绝旧写，须先在下游推进代次。异步复制切换可能丢锁或使计数回退，不能据此承诺强一致。
- **动手验证**：在 [DistributedLockDemo.java](../../07-distributed-system/examples/DistributedLockDemo.java) 用逻辑时间核对续期延长锁有效期、A 的迟到解锁不删 B 的锁；模拟代次 2 先写后，代次 1 被拒且值保持不变。示例手工给定代次，未验证真实 Redis、跨节点单调发号或存储的原子条件写。

## 4. 下游变慢时，限流、隔离、熔断和重试分别管什么？

- **原理追问**：令牌桶控放行速率和突发，不保证在途量；舱壁限制单个依赖占用的并发资源；熔断按最小样本和失败阈值从 `CLOSED` 转 `OPEN` 快速失败，再有限量 `HALF_OPEN` 探测。按剩余调用时限分配单次超时及退避；只重试允许幂等重放的瞬时失败。参见[容量、限流与背压](../../07-distributed-system/rate-limiting/dist-limit.md)和[熔断、超时与隔离](../../07-distributed-system/circuit-breaker/dist-breaker.md)。
- **故障场景**：支付调用变慢并拖住共享工作线程，多层立即重试会加剧积压。隔离慢依赖、控制入口速率与排队量，不对已熔断的调用立即重试；支付超时先查业务结果，不把超时当作未扣款。多个实例各自限流也不等于有全局配额。
- **动手验证**：在 [RateLimitDemo.java](../../07-distributed-system/examples/RateLimitDemo.java) 核对令牌用尽时拒绝、补足一个令牌后放行；在 [CircuitBreakerDemo.java](../../07-distributed-system/examples/CircuitBreakerDemo.java) 核对 `OPEN` 拒绝且计数、`HALF_OPEN` 超过探测配额即拒绝，一个舱壁满了不影响另一个。这些是逻辑时间/计数模拟；可另用可控时钟补写退避测试（未提供实现），断言剩余时间不够退避时不再发起调用。

## 5. 订单发号服务切换实例时，怎样避免重复 ID，又怎样衡量恢复？

- **原理追问**：雪花 ID 的时间、节点标识和毫秒内序列共同决定唯一性；活跃发号器需有不冲突的节点标识，且不能在同一时间段以相同标识重置序列。说明小幅回拨有界等待、大幅拒绝的取舍，也可选用持久化分配且不复用的号段。RTO 是恢复发号服务的时间目标，RPO 是可接受的状态丢失窗口，不能据此允许已发 ID 被复用。参见[全局 ID 与时钟回拨](../../07-distributed-system/distributed-id/dist-id.md)和[高可用与恢复目标](../../07-distributed-system/high-availability/dist-ha.md)。
- **故障场景**：备机接管时复用旧节点标识，但状态落后，或原主仍在发号。确认旧发号器失效并安全跨过已用时间窗口，或换不冲突的标识/号段后再接流量；无法证明唯一时暂停发号并告警。原主恢复不应未经核查就抢回发号权。
- **动手验证**：在 [DistributedIdDemo.java](../../07-distributed-system/examples/DistributedIdDemo.java) 核对同毫秒序号递增、不同 worker 的 ID 不同、小幅回拨仍递增而大幅回拨抛错；在 [HighAvailabilityDemo.java](../../07-distributed-system/examples/HighAvailabilityDemo.java) 核对原主恢复后仍为备机。两段分别模拟时钟和角色状态，不验证系统时钟等待、节点标识分配、故障切换协议或实际 RTO/RPO。
