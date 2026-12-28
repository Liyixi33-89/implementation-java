# 用户与订单管理系统：需求

状态（按能力拆分，不用一句「已完成」覆盖）：
- WAL 本地持久化 + 分层工程（Domain / Application / HTTP 端点 / 本地基准压测）：implemented + tested。
- 真实 MySQL 8.0 InnoDB 持久化：implemented + tested + **verified**（`MysqlOrderStore`，本机 8.0.45 实测）。
- MySQL 多 JVM 并发与跨进程幂等：**verified**（`MultiProcessNode`，3 JVM 共享 MySQL；`MysqlOrderStoreConcurrencyTest` 覆盖 `SKIP LOCKED`/锁等待/死锁重试）。
- Redis、RocketMQ：planned。生产认证授权：planned（当前 `TEST_HEADER` 测试身份注入，`TRUSTED_PRINCIPAL` 只认认证层注入头）。Spring Boot 集成：planned。

目标能力：阶段一基础切片，阶段三业务可靠性。

P0：用户自己的订单、商品/SKU、available/locked 生命周期、支付取消竞争；后续本地事务、券与 Outbox。

非目标：真实支付、多机房、高吞吐承诺；首先交付可测试规则与失败路径。

验收入口：演示用例、权限拒绝、边界测试、故障恢复、真实报告。
