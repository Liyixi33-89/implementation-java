---
title: AT、TCC 与 Saga 实验
id: dist-transaction
category: distributed-system
level: extension
content_status: reviewed
verification: verified
priority: low
prerequisites: ["dist-consistency"]
tags: ["Distributed Transaction", "TCC", "Saga", "AT"]
estimated_hours: 4
---

# AT、TCC 与 Saga 实验

## 1. 学习目标

区分 AT（自动快照回滚）、TCC（业务两阶段预留）与 Saga（长流程正向+逆向补偿）的适用场景与隔离性代价；能在 TCC 中落实幂等、空回滚与防悬挂三项保护；能按逆序执行 Saga 补偿并解释中间态可见窗口。

## 2. 前置知识

`dist-consistency`：[Outbox、补偿与对账](../consistency/dist-consistency.md)。

## 3. 核心概念

- **AT 模式（如 Seata AT）**：框架拦截 SQL 自动记录前后镜像并持有全局锁；二阶段提交异步删快照，回滚按后镜像校验后反向 SQL 恢复。
- **TCC（Try-Confirm-Cancel）**：业务代码拆出三段接口——`Try` 检查并预留/冻结资源，`Confirm` 实扣，`Cancel` 释放冻结。
- **空回滚（Empty Rollback）**：`Try` 未执行（网络超时或未到达）但协调器触发 `Cancel`，参与者必须记录状态并返回成功。
- **悬挂（Hanging）**：空回滚已经完成，此前被网络阻塞的 `Try` 才到达；参与者必须识别出“已取消”状态并拒绝冻结，否则资源永久锁死。
- **Saga 模式**：把分布式流程拆成多步本地事务 $T_1 \dots T_n$，若第 $k$ 步失败则逆序执行补偿 $C_{k-1} \dots C_1$；没有统一锁隔离，存在中间态可见。

## 4. 底层原理

跨数据库/跨服务的强一致（2PC/XA）在长网络路径下需要全程持锁等待协调器决议，吞吐受限且受协调器单点/阻塞风险影响；因此高并发业务通常在“Outbox + 消费端幂等”（见 `dist-consistency`）已经能覆盖的异步场景外，才审慎引入 TCC 或 Saga。TCC 通过显式 `frozen` 字段实现资源隔离，避免暴露中间未提交扣减，代价是业务侵入大且每个分支必须建立分支事务控制表保障三件事：重复调用幂等、先 Cancel 后 Try 防悬挂、未 Try 收 Cancel 记状态支持空回滚。Saga 无需改造外部接口为两阶段，适合接入无法冻结资源的第三方接口（如物流下单），但因每步已经直接提交本地事务，补偿时必须能容忍期间其他请求读到已提交中间态，且补偿动作本身也必须幂等、可重试（配合正向重试区分不可逆环节）。

## 5. 执行流程

1. TCC 正常：`Try(xid)` 校验冻结 → 全部分支 Try 成功 → `Confirm(xid)` 核销冻结；任一失败则协调器下发 `Cancel(xid)` 归还冻结。
2. TCC 异常防御：若协调器在 `Try` 到达前因超时下发 `Cancel(xid)`，参与者将分支状态记为 `CANCELLED` 并返回成功（空回滚）；随后迟到的 `Try(xid)` 检查到已为 `CANCELLED` 直接拒绝（防悬挂）。
3. Saga 正向与逆序补偿：依次执行 `T1 → T2 → T3`；若 `T3` 失败，对已成功的列表倒序执行 `C2 → C1`，保证状态回到初始平衡。

## 6. 代码示例

[DistributedTransactionDemo.java](../examples/DistributedTransactionDemo.java)：演示 TCC 冻结/确认/取消与幂等、空回滚后拦截悬挂 Try、以及 Saga 正常完成与第 3 步失败后严格按逆序执行前两步补偿的过程。

```powershell
java 07-distributed-system/examples/DistributedTransactionDemo.java
```

期望输出 `PASS DistributedTransactionDemo: TCC try/confirm/cancel, empty rollback, hang guard, Saga reverse compensation`。示例为单机状态模拟，未接入真实事务协调器。

## 7. 实战练习

1. 在 `DistributedTransactionDemo` 中增加“Confirm 短暂超时后重试两次”的场景，验证余额不会多扣；
2. 修改 `SagaOrchestrator`，让第 2 步的补偿操作第 1 次失败、第 2 次成功，补充有限重试与人工介入告警边界；
3. 对比评估：电商下单扣库存发积分场景，为什么主线优先用“本地事务 + Outbox + 幂等”，而不是一上来上 TCC 或 Saga？

## 8. 常见问题

- **忽视空回滚和防悬挂**：只在 `Cancel` 里把冻结减回去，结果 `Try` 晚到后冻结永远无人释放。
- **AT 模式跨非支持数据库或绕过代理改数据**：绕过数据源代理改库导致后镜像校验失效、回滚覆盖他人新写入。
- **Saga 补偿本身不可重试或有副作用**：补偿失败若直接丢弃会导致数据长期不一致，必须记录补偿任务表持久重试或报警。

## 9. 性能与风险

AT 依赖全局锁导致热点行并发争抢严重；TCC 将一次调用变为两到三次远程 RPC 并伴随分支日志落库开销；Saga 没有隔离性（脏写/脏读中间态需业务语义兜底）。在普通单体/同库场景中本地事务远更可靠，分布式事务不是默认起点。

## 10. 面试问题

1. 分布式项目中为什么通常优先考虑本地事务 + Outbox 而不是直接用 Seata AT 或 TCC？
   - 答题要点：引入协调器会增加运维复杂度、RPC 放大与全局锁争抢；大多数异步联动场景通过 Outbox 至少一次投递加消费幂等即可低成本收敛。
2. 解释 TCC 的三大异常：幂等、空回滚和防悬挂是如何解决的？
   - 答题要点：建立分支状态表（`xid + branchId` 唯一），Confirm/Cancel 按状态幂等；未见 Try 收 Cancel 插入 `CANCELLED` 记录实现空回滚；Try 发现已存在 `CANCELLED` 直接拒绝拦截悬挂。
3. Saga 缺少隔离性会带来什么问题，业务如何缓解？
   - 答题要点：步骤一提交后、步骤二失败补偿前，外界可能读到或消费中间状态（例如余额已扣但订单取消）；可通过业务状态标记（如 `PROCESSING`）、先预占再实扣或人工核查兜底缓解。

## 11. 验收标准

- 示例 `DistributedTransactionDemo.java` 编译运行通过；
- 能对比 AT、TCC、Saga 与 Outbox 的适用条件，且在代码中证明空回滚和防悬挂；
- 承认本实验仅覆盖单进程状态机，未验证真实协调器网络故障与多库压测。

## 12. 参考资料

- [Seata Documentation: AT, TCC & Saga Modes](https://seata.apache.org/docs/overview/what-is-seata/)
- [Microservices.io: Pattern Saga](https://microservices.io/patterns/data/saga.html)
