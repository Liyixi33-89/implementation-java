# 技术决策记录

## ADR-001：先单进程调度器 + WAL，暂不接 MySQL/MQ（2026-12-24）
- **问题**：完整分布式调度需要 DB 抢占、MQ 与多实例部署，但当前约束是零第三方依赖。
- **决定**：先用 JDK 21 实现单进程 `TaskScheduler`（内部锁串行）+ Append-Only WAL 持久化替身，跑通租约/fencing、重试、取消与恢复规则。
- **代价**：不能证明多实例并发抢占与跨进程 fencing；需后续用 MySQL 行锁替换 WAL 替身。

## ADR-002：用单调递增 fencing token + 租约截止实现防串写（2026-12-24）
- **问题**：执行者可能超时/宕机后恢复并迟到提交，简单"状态=running"无法区分当前与过期的执行者。
- **决定**：每次 `claim` 递增 `leaseToken` 并写 `leaseDeadlineMs`；`complete`/`fail` 必须同时满足"token 匹配且 `now < leaseDeadlineMs`"；取消时也递增 token 使在途执行者失效。
- **证据**：`TaskSchedulerTest` 覆盖旧 token、过期 token、取消后提交三类拒绝；[TaskLeaseDemo.java](../code/TaskLeaseDemo.java) 保留为规则入口。
- **撤销条件**：接入真实 MySQL 时以 `UPDATE ... WHERE token = ? AND lease_deadline > NOW()` 条件更新的影响行数替代进程内判定。

## ADR-003：重试用退避时间 + 次数上限，超过即 DEAD（2026-12-24）
- **决定**：可重试失败置 `FAILED` 并写 `nextRunAtMs = now + retryBackoffMs`，到期后可再抢占；`attempts > maxRetries` 直接 `DEAD`，不再自动重试，避免毒任务无限循环。
- **代价**：需要人工/运维介入口处理 DEAD 任务（与项目二死信思路一致）。
