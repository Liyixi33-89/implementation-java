# API 与事件契约

状态：已交付本地 HTTP 管理端点（`ConfigHttpServer`：`POST /configs`、`GET/PUT /configs/{key}`、`POST /configs/{key}/rollback`、`GET /configs/{key}/audits`），含安全边界（`X-Admin-Token`、`X-Operator`、请求体上限 64KiB）。

## 端点

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/configs` | 创建 `{key, type, value}` → 201（已存在 409） |
| GET | `/configs/{key}` | 读取当前值+版本+类型 |
| PUT | `/configs/{key}` | 发布 `{expectedVersion, value, comment}` → 200（版本冲突 409） |
| POST | `/configs/{key}/rollback` | 回滚 `{expectedVersion, targetVersion, comment}` → 200 |
| GET | `/configs/{key}/audits` | 审计列表（action/from/to/operator） |

## 错误语义

- 400 `VALIDATION_ERROR`（缺 key / 类型非法 / JSON 非法）
- 401 `UNAUTHENTICATED`（写操作缺 `X-Admin-Token`）
- 404 `NOT_FOUND`
- 409 `CONFIG_EXISTS` / `VERSION_CONFLICT`（含 expected/actual）
- 413 `PAYLOAD_TOO_LARGE`（请求体 > 64KiB）

## 请求校验与认证

- 请求校验：`key` 非空、`type` 合法、值按类型校验（JSON 严格语法）。
- 认证：写操作 `X-Admin-Token`；操作者 `X-Operator`（认证层注入），请求体 `operator` 仅 `(claimed)` 兜底。
- 请求体上限：`MAX_BODY_BYTES = 64KiB`，超限 413。

## 事件契约（planned）

配置变更事件（key、version、operator、atMs、traceId）与长连接推送订阅（SSE/WebSocket）仍为 planned；当前客户端按版本拉取（`ConfigClient.refresh`）。
