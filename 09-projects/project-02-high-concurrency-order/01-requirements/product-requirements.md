# 高并发订单系统：需求

状态：本地可运行切片已交付（双日志恢复切片 + 秒杀预扣：意图优先 / Redis Lua 适配器 / 崩溃恢复 / 重建 / HTTP 端点 / 对照压测）。
- 已 **verified**（本机真实环境实测）：真实 MySQL 8.0 持久化（`MysqlSeckillStore`）、真实 Redis Lua 适配器（`RespStockStore`）、真实 RocketMQ 5.3.1 Outbox 投递/消费（`SeckillMqDemo`）、跨进程 3 JVM（`SeckillMultiProcessNode`）、Redis Cluster/Sentinel 路由与故障切换、MySQL 主从复制、服务注册中心与网关/限流。
- 仍为 planned：网关限流按任意业务 key 配置化、真实认证授权层（OAuth/登录）；真实 MySQL + Redis 的取消释放恢复完整失败窗口验证列入待复验。

目标能力：阶段二局部练习，阶段三至四综合。

P0：可靠预扣事实、请求幂等、锁定/确认/释放、重复/乱序消息、补偿、对账与重建。

非目标：真实支付、多机房、高吞吐承诺；首先交付可测试规则与失败路径。

验收入口：演示用例、权限拒绝、边界测试、故障恢复、真实报告。
