# 代码入口

[ReservationDemo.java](ReservationDemo.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。

`java 09-projects/project-02-high-concurrency-order/code/ReservationDemo.java`

## 本地预扣恢复切片（JDK 21，零第三方依赖）

对应 [本地预扣与恢复切片](../02-architecture/local-reservation-recovery.md) 的双日志契约：

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 模型 | [ReservationModels.java](reservation/ReservationModels.java) | `RequestKind`/`Decision`/`Status`/`Outcome`、中断与日志完整性异常、`(userId, requestId)` 键与稳定预扣号 |
| 双日志存储 | [DualLogStore.java](reservation/DualLogStore.java) | 两份 Append-Only 日志（META 头 + CRC32 校验 + FileChannel force）、重开重放、跨日志一致性校验、由成功回执推导可用库存 |
| 协调者 | [ReservationCoordinator.java](reservation/ReservationCoordinator.java) | 正常/重复/冲突/缺货/UNKNOWN 冻结/中断恢复/补终态 五条时序，不做自动回补 |
| 切片验收 | [LocalRecoverySliceTest.java](reservation/LocalRecoverySliceTest.java) | 逐点注入 `AFTER_INIT`/`AFTER_DISPATCHED`/`AFTER_RECEIPT`，验证截断/篡改/epoch 不符/缺失日志拒绝启动 |

运行方式：

```powershell
python -B scripts/run_examples.py
```

## 当前边界

本地切片只使用临时目录 + JDK `FileChannel`，通过显式注入点模拟中断；**不连接 Redis、MySQL、MQ，不做真实进程强杀、掉电持久性、多进程并发写同一对文件，也没有 HTTP 接口与对照压测**。完整协议（真实 Redis 原子脚本、可靠意图存储、支付/释放、Outbox 与幂等消费、冻结收敛重建、HTTP 与对照压测）仍待后续切片。