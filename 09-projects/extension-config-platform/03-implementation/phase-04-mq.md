# HTTP 管理端点与安全边界

已交付：`cfg.ConfigHttpServer`（JDK `HttpServer` + 有界线程池）。

## 端点

- `POST /configs` 创建 `{key, type, value}`
- `GET /configs/{key}` 读取当前值+版本
- `PUT /configs/{key}` 发布 `{expectedVersion, value, comment}`
- `POST /configs/{key}/rollback` 回滚 `{expectedVersion, targetVersion, comment}`
- `GET /configs/{key}/audits` 审计记录

## 安全边界（审查修复 CFG-004/005）

- **认证**：写操作要求 `X-Admin-Token` = `setAdminToken(...)` 配置的令牌；未配置令牌时写操作 401。`setAuthRequired(false)` 仅供本地测试。
- **操作者身份**：审计 `operator` 取自认证层注入的 `X-Operator` 头；请求体 `operator` 仅兼容兜底并标注 `(claimed)`，客户端不能自填可信身份。
- **请求体大小上限**：`MAX_BODY_BYTES = 64 KiB`，`readNBytes(MAX+1)` 判断，超限 413 `PAYLOAD_TOO_LARGE`；不无限 `readAllBytes`。
- **错误语义**：400 校验失败 / 401 未认证 / 404 不存在 / 409 冲突 / 413 超限。

## Gate（已通过）

- 正常 CRUD + 审计 + 校验 + 409 冲突；10 线程同 `expectedVersion` 并发只 1 成功 9 冲突。
- 无令牌 401、超大请求体 413、审计 operator 来自认证头（`ConfigHttpServer` 自检）。

## 仍未完成（planned）

真实 MySQL 存储、长连接/推送订阅、多实例分布式订阅。
