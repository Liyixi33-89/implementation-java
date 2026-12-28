# 架构

## 当前实现（分层单体，同一 JVM 内运行）

```
HTTP 接入（OrderHttpServer）
  → Authentication（身份解析边界）
  → Authenticated Principal
  → OrderApplication（应用用例编排）
  → 订单 / 库存 / 预扣规则（OrderDomain）
  → OrderStorePort（存储端口）
      ├── WalOrderStore：零依赖本地单进程教学实现
      └── MysqlOrderStore：真实 InnoDB 持久化与并发实现
```

- **下单与幂等**：先登记 `(userId, requestId)`、请求指纹和领取租约，再在**同一个数据库事务**里提交订单、预扣、库存、流水、Outbox 与审计，最后回写幂等结果。回写前中断，重试仍用原键；租约到期后先查已提交订单，存在则回填，不存在才重新执行。
- **支付与取消**：只有待支付状态允许迁移。合法赢家按本订单预扣明细确认或释放；竞争失败返回冲突。支付只是本地状态变更，不触发真实支付渠道。
- **Outbox 与对账**：本地中继领取后消费，再按领取者确认；未确认可能重投，按事件 ID 去重。对账检查订单、预扣、库存与相关流水，不将「发布完成」等同跨组件恰好一次。

## 两种存储适配器（不要混为一谈）

| 适配器 | 定位 | 事务/并发能力 | 证据 |
| --- | --- | --- | --- |
| `WalOrderStore` | 零依赖、本地、单进程教学实现 | 进程内锁串行 + 追加日志重放；**不提供**数据库事务隔离、提交刷盘、多进程协调 | 本地示例断言 |
| `MysqlOrderStore` | 真实 MySQL 8.0 InnoDB 持久化 | 单事务提交订单/库存/预扣/流水/Outbox/审计；条件更新；`FOR UPDATE SKIP LOCKED` 领取；死锁/锁等待重试；多连接与跨进程并发 | `MysqlOrderStore`、`MysqlOrderStoreConcurrencyTest`（多连接、锁等待、死锁、`SKIP LOCKED`）、`MultiProcessNode`（3 JVM 共享 MySQL 幂等） |

**WAL 的限制只属于 `WalOrderStore`，不是整个项目的限制。** 架构能力以 `MysqlOrderStore` 为准；WAL 仍是默认门禁（零依赖）的替身。

## 认证边界（本 Demo 的边界，不等于已完成生产认证）

```
HTTP Request → Authentication → Authenticated Principal → OrderApplication → OrderStore
```

- 默认 `identityMode = TEST_HEADER`：`X-User-Id` 是**测试身份注入**，客户端可以伪造，不能描述为「已完成真实认证」。
- `identityMode = TRUSTED_PRINCIPAL`：只接受认证层/网关覆写的 `X-Authenticated-User`，缺省返回 401（`OrderHttpServer.setIdentityMode`）。
- 内部管理端点 `/api/internal/outbox/relay`、`/api/internal/reconcile`：配置 `X-Internal-Token`（`setInternalToken`）后必须匹配；未配置时只接受回环地址访问。经反向代理或网关暴露前必须配置令牌或网络隔离。
- `OrderHttpServer` 用正则解析扁平 JSON（零依赖教学实现）：不处理嵌套结构、转义字符串与严格 JSON 语法校验，超大请求体/字段类型错误需在 Spring Boot 版本中用成熟 JSON 库覆盖。

## 持久性边界（保留，不被「项目更完整」的表述覆盖）

不同等级的验证不能互相替代：

1. **进程内异常后重放**：WAL 重放、故障注入（已做）。
2. **进程被强制终止后的恢复**：WAL 落盘 + `FileChannel.force`；未做掉电级验证。
3. **操作系统崩溃或掉电后的持久性**：未验证（需要 fsync 语义/掉电模拟）。
4. **多进程并发写入**：仅 `MysqlOrderStore` 路径已验证（跨进程 3 JVM）；WAL 路径未验证（单进程锁）。

WAL 重放与故障注入不等于真实数据库事务，也不能证明掉电持久性；`MysqlOrderStore` 的 InnoDB 实测也只覆盖 MySQL 自身的事务/锁语义。

## 待验证边界

- Spring Boot 集成、真实认证授权层（OAuth/登录）、真实支付渠道。
- 分布式事务与跨服务最终一致（Outbox + 对账之外）。
