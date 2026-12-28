# 管理接口与调度入口

已交付：`task.TaskHttpServer`（JDK `HttpServer` + 有界线程池）。

## 交付内容

- **端点**：`POST /tasks` 注册、`GET /tasks/{id}` 查询、`POST /tasks/{id}/cancel` 取消、`GET /tasks` 列表。
- **语义**：注册幂等 201 / 冲突 409 `TASK_CONFLICT` / 缺 taskId 400；不存在 404；已取消/成功/DEAD 不可再取消 409。
- **并发注册**：10 线程并发注册同名任务只创建 1 个。
- **租约过期/假 token**：HTTP 端到端验证过期租约可抢占、旧 token 提交被拒。
- **MQ 触发执行**：**planned**（尚未接 RocketMQ/Kafka；调度入口目前为 HTTP + 手动 `pollOnce`）。

## Gate（已通过）

- `TaskHttpServer` 自检：注册/冲突/查询/取消/并发注册/租约过期与假 token 拒绝。
