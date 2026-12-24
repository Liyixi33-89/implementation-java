# 故障测试任务

## 本地切片的验收矩阵

先看 [双日志恢复时序](../02-architecture/local-reservation-recovery.md)。下列是本地自测必须满足的断言，不是分布式演练或恢复耗时数据。

| 注入点 | 重开日志后预期 |
| --- | --- |
| `INIT` 已追加、未派发 | 同键不同参冲突；同参可继续，并且只产生一条新回执、只扣减一次 |
| `DISPATCHED` 已追加、无回执 | 返回 `UNKNOWN`，新的预扣也暂停；不把暂时查不到当作可重扣、可回补 |
| 回执已追加、终态未写 | 同键同参只补写终态。成功回执已扣减、不再扣；缺货回执回放仍缺货、不改库存 |
| 请求已结束但找不到对应回执 | 启动失败，不以初始库存重新开始 |
| 日志缺失、末尾记录截断、epoch 错误 | 拒绝启动或拒绝陈旧命令；不创建缺失日志、不吞掉异常后继续接单 |

## 本地切片执行结果（2026-12-24，JDK 21.0.12.1）

`LocalRecoverySliceTest` 已在 `python -B scripts/run_examples.py` 中通过（104/104），逐项对应上表：

- `AFTER_INIT`：重开后同键异参 `CONFLICT`，同参可继续且只产生一条回执、只扣一次；
- `AFTER_DISPATCHED`：无回执返回 `UNKNOWN`、`frozen()==true`、新预扣返回 `FROZEN`、`recover()` 不补写也不回补；
- `AFTER_RECEIPT`：重开后库存已按回执扣减、请求停在 `DISPATCHED`；`recover()` 只补写 `RESERVED` 终态、不重复扣减并解除冻结；
- 终态无回执：`DualLogStore.open` 抛 `LogIntegrityException` 拒绝启动；
- 末尾截断、校验和不符、epoch 不匹配：拒绝启动；缺失日志时不创建文件；已存在日志目录不覆盖初始化。

## 秒杀预扣切片执行结果（2026-12-24，JDK 21.0.12.1）

`SeckillSliceTest` 已在 `python -B scripts/run_examples.py` 通过（114/114），对应 docs/03 §3.3 恢复矩阵：

- `AFTER_INIT`：重启后 INIT 未过期 → 扫描重试预扣，只扣一次；二次恢复幂等；
- `AFTER_REDIS`：receipt 已存在 → 补 DB 锁定，不再扣减；
- `AFTER_LOCK`：订单已建、Outbox 未写 → 恢复补写事件，不重复锁定；
- receipt 丢失：标 `RECONCILING`，不自动回补 Redis、不猜成功；
- 旧 epoch 残留 INIT：Lua 返回 -3，恢复不推进、不扣减；新 epoch 请求可正常预扣；
- 二次确认对账：第一轮只登记不修复；第二轮 `STOCK_TOTAL_MISMATCH` 转人工且不自动覆盖 Redis；
- 30 并发抢 10 件：恰好 10 成功 20 售罄，DB/Redis 守恒、对账 0 差异。

真实 Redis 3.0.504 冒烟（`RespStockStore`）：RESP 编解码、预扣/幂等/不足/epoch/未初始化/归还幂等全部符合预期。

## 后续真实故障验收

仍需验证真实持久层与 Broker：事实提交后通知前、消费提交后 ACK 前、旧 worker 恢复、重建期间迟到写，以及重放的业务/库存对账。每种故障需记录真实环境、命令、退出或重试证据及恢复边界；本地注入结果不代替进程中止、掉电或跨节点验证。
