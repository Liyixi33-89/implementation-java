# 数据库设计任务

**MySQL 集成仍为 planned。** 当前 [WalOrderStore](../code/order/infrastructure/WalOrderStore.java)将状态保存在内存并追加本地 WAL，用于单进程测试与重放；不是 JDBC 适配器，不能证明 InnoDB 事务语义。

实施交付：实体与字段、主外键/唯一约束、查询索引、订单预扣状态/幂等请求、Outbox 租约、流水、审计与对账记录。确定哪些写操作必须同事务；若 claim 和结果回写分开提交，必须以稳定业务关联补查未知结果。

验收：用隔离的真实 MySQL 实例验证唯一键竞争后的回滚和业务结果核对、支付/取消条件更新、库存锁等待与死锁恢复、Outbox `FOR UPDATE SKIP LOCKED` 领取和过期重投。不把不同请求的重复键错误当成功，不以 H2 或单进程锁替代 InnoDB 验证。引入 JDBC 驱动前需确认依赖。
