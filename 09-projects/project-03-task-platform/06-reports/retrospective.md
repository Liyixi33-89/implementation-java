# 复盘报告

状态：**本地切片阶段已复盘**。真实数据库/MQ 与分布式部署未验证，不作为整项目最终验收。

## 交付

- [代码入口](../code/README.md)：`task` 包（`TaskModels`、`TaskScheduler`、`TaskWorker`、`TaskHttpServer`、`TaskSchedulerTest`）+ 保留的 `TaskLeaseDemo.java`。
- **已实现**：任务注册（幂等/冲突）、租约 + fencing token、重试退避与 DEAD、取消、超时抢占、过期租约恢复、WAL 重放、HTTP 管理端点（`POST /tasks`、`GET /tasks/{id}`、`POST /tasks/{id}/cancel`、`GET /tasks`）。
- **未实现**：真实 MySQL 行锁抢占、MQ 触发、多实例部署、真实压测。

## 失败/根因（本地开发期）

- `Task.leaseToken` 是字段而非 record 访问器，测试中误用 `leaseToken()` 导致编译失败 → 改为字段访问；`TaskView` 是 record 必须用访问器。
- 租约测试写 `complete(..., 600)` 时恰落在租约截止（`500 + 100`），被正确拒绝 → 调整到租约窗口内，属于测试时间点误判而非实现缺陷。
- HTTP 端到端里 `scheduler.claim` 抢到了其它 PENDING 任务 → 租约用例改用独立调度器实例，避免依赖任务表顺序。

## 未解决风险与后续

- 单进程锁 + WAL 只证明规则；多实例并发抢占必须用 DB 条件更新/`FOR UPDATE SKIP LOCKED` 重新验证。
- 未做性能测量，不填 QPS/P99 数字。
