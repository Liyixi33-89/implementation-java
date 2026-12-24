---
title: HTTP 与 REST API
id: eng-http
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: []
tags: ["HTTP", "REST", "API"]
estimated_hours: 3
---

# HTTP 与 REST API

## 1. 学习目标

能用正确的 HTTP 方法、状态码与资源命名设计订单 API；说清 401/403、幂等方法的语义、分页边界与协议层错误；能用一个可运行的服务器验证这些语义。

## 2. 前置知识

无前置主题 ID。需要会基本 Java 与 IO（见 `java-io` 可选）。

## 3. 核心概念

- **方法语义**：`GET` 读取（安全且幂等）、`POST` 创建（非幂等）、`PUT` 全量替换（幂等）、`PATCH` 局部更新、`DELETE` 删除（幂等）。
- **状态码**：200/201/204 成功、400 参数错误、401 未认证、403 无权限、404 不存在、405 方法不允许、409 冲突、429 限流、500/503 服务端错误。
- **幂等**：同一请求重复执行效果相同。`PUT`/`DELETE` 天然幂等；`POST` 需 `Idempotency-Key` 头。
- **分页**：`page/size` 或游标；`size` 设上限（如 100），越界返回 400。
- **资源命名**：名词复数 + 层级，如 `/orders`、`/orders/{id}`，动作放方法或子资源。

## 4. 底层原理

HTTP 是无状态请求/响应协议：请求行 + 头 + 体；响应状态行 + 头 + 体。`401` 缺认证，`403` 已认证但无权；混用会让客户端错误地重试或跳登录。`POST` 非幂等，网络重试可能产生重复订单，所以需要幂等键；`PUT`/`DELETE` 的重复执行应由服务端做成幂等（删除不存在返回 204 或 404 均可，但要一致）。

## 5. 执行流程

请求 → 认证（缺失 401）→ 授权（越权 403）→ 参数校验（400）→ 幂等检查（409 或回放）→ 资源不存在（404）→ 执行 → 201/200/204。协议层错误（405、415）在路由/内容协商阶段返回。

## 6. 代码示例

[HttpDemo.java](../examples/HttpDemo.java)：基于 JDK `HttpServer` 的订单 API：缺身份 401、越权 403、不存在 404、分页越界 400、`Idempotency-Key` 重放 POST 不新增、`PUT`/`DELETE` 幂等、`DELETE` 重复返回 204。

```powershell
java 08-engineering/examples/HttpDemo.java
```

期望 `PASS HttpDemo`。示例只监听回环地址、随机端口，并在结束前 `server.stop(0)`。

需要定位建连、TLS 握手、连接复用或读超时问题时，见 [TCP、HTTPS 与连接生命周期](eng-network-tcp.md)；HTTP 响应语义不能替代连接层诊断。

## 7. 实战练习

设计订单 API 文档并实现（或写契约）：
1. `GET /orders?page=&size=`：分页边界 `page<1`、`size>100` 返回 400；
2. `POST /orders`：必须带 `Idempotency-Key`，相同键同参数回放、不同参数 409；
3. `GET /orders/{id}`：非本人 403、不存在 404；
4. `PUT /orders/{id}` 与 `DELETE /orders/{id}` 幂等；
5. 缺身份 401、无权限 403 不能混用。

## 8. 常见问题

- 把"无权限"返回 401，客户端会反复跳登录页——401 是未认证，403 是已认证无权。
- `POST` 没幂等键，超时重试产生重复订单。
- 用 `GET` 做写操作：缓存/代理可能重放，且违反安全语义。
- 分页 `size` 不设上限，被拉全量数据导致慢查询/OOM。
- 状态码全部返回 200 + 业务码，前端与监控无法按协议区分成功率。

## 9. 性能与风险

分页必须走索引（见 `mysql-optimize`）；响应体不要返回内部堆栈与敏感字段；大列表考虑游标分页。安全：鉴权在服务端、对越权访问一律 403 不泄露资源是否存在（或按业务约定 404 隐藏）；限流返回 429 并带 `Retry-After`。不要信任客户端传来的金额/价格。

## 10. 面试问题

1. 401 与 403 的区别？答：未认证 vs 已认证无权。
2. 哪些方法幂等？POST 如何做到幂等？答：GET/PUT/DELETE 幂等；POST 用 Idempotency-Key + 唯一约束。
3. `PUT` 与 `PATCH` 区别？答：全量替换 vs 局部更新。
4. 分页怎么设计？答：page/size 有上限或游标；深分页问题。
5. 如何设计 REST 资源？答：名词复数、层级、方法表达动作。

## 11. 验收标准

示例通过；独立练习覆盖 401/403/404/400/409、幂等 POST/PUT/DELETE、分页边界；能解释状态码选择。

## 12. 参考资料

- [RFC 9110 HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110.html)
- [JDK 21 HttpServer](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpServer.html)