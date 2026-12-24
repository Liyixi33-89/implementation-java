# 测试用例任务

当前已交付并通过的本地零依赖测试（由 `python -B scripts/run_examples.py` 统一编译执行）：

| 类别 | 覆盖场景 | 所在测试入口 |
| --- | --- | --- |
| 双日志恢复切片 | 正常/重放/冲突/缺货、`AFTER_INIT`/`AFTER_DISPATCHED`/`AFTER_RECEIPT` 恢复、截断/CRC 篡改/epoch 不符/缺失日志拒绝启动 | [LocalRecoverySliceTest.java](../code/reservation/LocalRecoverySliceTest.java) |
| 意图优先预扣 | 正常 `QUEUING`、重复 `ALREADY_JOINED`、同键异参 `REQUEST_CONFLICT`(409)、缺货 `SOLD_OUT`、活动关闭 `ACTIVITY_CLOSED` | [SeckillSliceTest.java](../code/seckill/SeckillSliceTest.java) |
| 崩溃恢复矩阵 | `AFTER_INIT`/`AFTER_REDIS`/`AFTER_LOCK` 三种注入恢复、receipt 丢失转 `RECONCILING`、二次确认对账（A/B/C 分级） | [SeckillSliceTest.java](../code/seckill/SeckillSliceTest.java) |
| 重建（epoch/fencing） | 冻结窗口拒写 503、旧 epoch Lua 返回 -3、负可售停重建、在途未收敛不重建、失败用新 epoch 重试 | [SeckillRebuildTest.java](../code/seckill/SeckillRebuildTest.java) |
| HTTP 端点 | `/seckill/reserve`、`/seckill/result/{no}`、订单 `pay`/`cancel`、`/internal/reconcile`、`/internal/rebuild`；401/400/200/409/429/503 语义 | [SeckillHttpServer.java](../code/seckill/SeckillHttpServer.java) |
| 真实 Redis 冒烟（可选） | RESP 编解码 + Lua 预扣/幂等/库存不足(-1)/epoch(-3)/未初始化(-2)/归还幂等（真实 Redis 3.0.504 实测通过） | [RespStockStore.java](../code/seckill/RespStockStore.java) |

**尚未覆盖**：真实 MySQL（仍为 WAL 替身）、真实 MQ 投递、跨进程并发写、MySQL/Redis/MQ 集群压测（planned）。
