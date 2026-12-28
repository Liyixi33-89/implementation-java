# 业务规则

## 秒杀预扣

- **请求指纹**：`activityId + userId + quantity` 的 SHA-256；同键异参（同用户不同数量/活动）→ 409 `REQUEST_CONFLICT`。
- **意图优先**：短事务 A 落 `INIT` → Redis Lua 原子预扣 → 短事务 B 置 `RESERVED` → DB 锁定建单 → Outbox。
- **幂等**：同用户重复请求 → `ALREADY_JOINED`（200）不重复扣减；Redis 预扣 receipt 幂等（返回 2）。
- **库存**：Redis 可售 = `total - db_locked - db_sold - reserved`；DB 守恒 `available + locked + sold = total`。
- **售罄**：不足返回 `SOLD_OUT`（200）；Redis 返回 -1 时预扣标 `SOLD_OUT`。

## 订单支付与取消

- **支付**：`WAIT_PAY → PAID`（DB `locked→sold`，Redis 不动）；支付与 `SEC_ORDER_PAID` Outbox 同事务提交。
- **取消**：`WAIT_PAY → CANCELLED`（DB `locked→available` 并写 `RELEASE` 流水），并归还 Redis。
- **释放状态机**（跨系统）：`NONE → DB_RELEASE_COMMITTED → REDIS_RELEASE_PENDING → REDIS_RELEASED`。
  DB 取消成功但 Redis 归还失败 → 停在 `REDIS_RELEASE_PENDING`；`recover()` 按稳定 release id（`releaseReceiptKey(activityId, orderNo)`）幂等重试；`reconcile()` 登记 `REDIS_RELEASE_PENDING` 差异。
  **不能凭 DB `RELEASE` 流水判定 Redis 已归还。**
- **竞争**：支付/取消只有 1 个赢家；重复取消幂等（released 0）。

## 对账与重建

- **对账**：边界（未冻结、无在途、四段可读）→ 逐笔核对；首次发现只登记不修复，第二轮按 A/B/C 分级：A 自动幂等修复、B 退避重试、C 转人工；`STOCK_TOTAL_MISMATCH` 绝不自动以 DB 覆盖 Redis。
- **重建**：epoch+1 冻结 → 等在途收敛 → 快照 → `redis_available = total - locked - sold - reserved`（<0 停止转人工）→ 新 epoch 写 Redis → 校验归属等式 → 恢复 ACTIVE；失败保留冻结状态（fail-closed）。

## 网关与限流

- 限流维度：接口 → 活动 → 用户 → IP → 全局，**顺序短路**（前序拒绝不再消耗后续桶）；路径归一化（去 query/尾斜杠）。
- Redis 限流故障策略：`ALLOW / DENY / FALLBACK_LOCAL`，默认 `DENY`（fail-closed）。
- 身份信任：`X-Authenticated-User` 优先；`setRequireAuthenticatedUser(true)` 时缺认证头 401；`X-Forwarded-For` 只在可信代理内解析。
- 订阅缓存一致性：`setStrictConsistency(true)` 路由前比对缓存与注册中心，不一致以注册中心为准并计数。

## 不变量

- 库存不为负且守恒；重复动作不重复生效；旧 epoch/旧 token 不能提交；未知超时先查事实。
- 规则变更需更新测试与技术决策，不允许只改状态字符串。
