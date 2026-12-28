# 数据库设计任务

**MySQL 8.0 集成已落地（本地实测）。** 新增 [MysqlOrderStore](../code/order/infrastructure/MysqlOrderStore.java)（`OrderStorePort` 的 JDBC 适配器）与 [schema.sql](../code/order/infrastructure/schema.sql)（InnoDB utf8mb4 九张表：`sku_stock`/`orders`/`reservation`/`idempotency`/`stock_ledger`/`outbox_event`/`audit_log`/`consumed_event`/`id_seq`）。
- 事务边界：下单/支付/取消在单个 JDBC 事务内原子提交订单、库存、Reservation、流水、Outbox 与审计；任一步失败整体回滚。
- 并发安全：库存条件更新（`UPDATE sku_stock SET available=available-? ... WHERE sku=? AND available>=?`）、订单状态条件更新（`WHERE status='WAIT_PAY' AND version=?`）、幂等键主键唯一 + 条件更新；序号取用全局 `AUTO_INCREMENT` 表 `id_seq`（`LAST_INSERT_ID`）避免并发主键冲突。
- 约束：`uk_order_user_request`（业务唯一键兜底防重复成单）、`uk_ledger_order_action`、`ck_sku_conservation`（库存守恒 CHECK）。
- 实测证据：`MysqlOrderStore` 自测通过（8.0.45 真实库）——崩溃后回填回放、同键异参冲突、支付后不可取消、Outbox 领取/确认/消费幂等、**10 并发抢 8 件恰好 8 成功 2 失败**、对账 0 差异、`locked=8/sold=2/available=0` 守恒。
- 保留 [WalOrderStore](../code/order/infrastructure/WalOrderStore.java) 作为零依赖默认替身（门禁离线可复现）；MySQL 不可达时示例输出 SKIP + 离线 schema 校验，不伪造结果。
- 已补齐（原「仍有差距」项已实现）：`FOR UPDATE SKIP LOCKED` 版本的 Outbox 领取（`MysqlOrderStore`）；死锁/锁等待专项压测（`MysqlOrderStoreConcurrencyTest`：1213/1205 重试 3 次退避、1205 约 1s 等待、4 连接 `SKIP LOCKED` 领取 30 条无重复）；跨进程多实例部署（`MultiProcessNode`：3 JVM 共享 MySQL 幂等验证 = verified）。
- 仍为 planned：Redis、RocketMQ 集成；生产认证授权层。

实施交付：实体与字段、主外键/唯一约束、查询索引、订单预扣状态/幂等请求、Outbox 租约、流水、审计与对账记录。确定哪些写操作必须同事务；若 claim 和结果回写分开提交，必须以稳定业务关联补查未知结果。

验收：用隔离的真实 MySQL 实例验证唯一键竞争后的回滚和业务结果核对、支付/取消条件更新、库存锁等待与死锁恢复、Outbox `FOR UPDATE SKIP LOCKED` 领取和过期重投。不把不同请求的重复键错误当成功，不以 H2 或单进程锁替代 InnoDB 验证。引入 JDBC 驱动前需确认依赖。
