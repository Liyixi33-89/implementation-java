---
title: 反向代理与入口治理
id: middleware-nginx
category: middleware
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-http"]
tags: ["Nginx", "Reverse Proxy", "Gateway"]
estimated_hours: 4
---

# 反向代理与入口治理

## 1. 学习目标

说清 Nginx 作为入口的职责（路由、转发头、负载均衡、超时、限流、安全头）；会用 location 最长前缀匹配做路由；理解 `X-Forwarded-For` 追加与 Host 改写；知道上游健康检查与全部不可用时的 502。

## 2. 前置知识

`eng-http`：[HTTP 与幂等重试](../../08-engineering/network/eng-http.md)。

## 3. 核心概念

- **反向代理**：接收客户端请求转发到上游；隐藏后端拓扑。
- **location 匹配**：前缀匹配取最长；可精确匹配、正则匹配。
- **转发头**：`X-Forwarded-For` 追加客户端 IP；`X-Forwarded-Proto`；`Host` 设为上游 host；透传 `X-Trace-Id`。
- **上游健康检查**：连续失败 N 次摘除（被动），恢复后加回；主动健康检查需模块。
- **负载均衡**：`upstream` 内 `weight`/`least_conn`/`ip_hash`。
- **超时**：`proxy_connect_timeout`、`proxy_read_timeout`、`proxy_next_upstream` 重试。
- **限流**：`limit_req`（漏桶，`rate` + `burst`）、`limit_conn`；超限返回 503（可配 429）。
- **安全头**：`X-Content-Type-Options: nosniff`、`X-Frame-Options`、`HSTS`、`Referrer-Policy`。
- **静态资源**：直接返回文件，减少上游压力；`try_files` 回退。

## 4. 底层原理

Nginx 用事件驱动（epoll/kqueue）处理大量连接，master/worker 模型。`location` 按配置规则匹配请求 URI，决定 root/proxy_pass/静态文件。转发头由 Nginx 追加（已有 XFF 则逗号拼接），后端取客户端真实 IP 应读 XFF 最后一跳或配置 `real_ip`。限流的 `burst` 用队列延迟处理，超过 `burst+nodelay` 直接拒绝。健康检查靠被动计数（失败次数）或 `upstream` 主动探测。

## 5. 执行流程

客户端 → 安全头/限流 → location 匹配 → 选 upstream（算法 + 健康）→ 改写头 → 转发 → 响应回传（可缓存）。

## 6. 代码示例

[NginxDemo.java](../examples/NginxDemo.java)：最长前缀匹配（`/api/orders` 优先于 `/api/`）、未知路径返回 null 与默认 location 兜底、XFF 追加、Host 改写、trace 头透传、上游连续失败摘除、全部不可用报错、limit_req 与 burst、安全响应头、超时配置。

```powershell
java 06-middleware/examples/NginxDemo.java
```

期望 `PASS NginxDemo`。

## 7. 实战练习

1. 配置 `/api/orders`、`/api/`、`/static/` 三个 location，验证最长前缀优先；
2. 验证 `X-Forwarded-For` 追加客户端 IP、`Host` 改为上游、`X-Trace-Id` 透传；
3. 上游连续失败 3 次后摘除，后续请求不再打给它；全部不可用时明确报错；
4. 配置 `limit_req` 每秒 2 次 `burst 1`，第 4 个请求返回 503；
5. 配置安全响应头并说明每个头的作用。

## 8. 常见问题

- 后端拿到的客户端 IP 是代理 IP（未读 XFF 或未配 `real_ip`）。
- 只配 `proxy_read_timeout` 不配连接超时。
- 重试默认对所有请求（包括非幂等 POST）→ 重复下单。
- `limit_req` 的 burst 没配，正常突发被打回。
- 缺少安全响应头（点击劫持、MIME 嗅探风险）。
- 静态资源走了后端（增加上游负载）。

## 9. 性能与风险

Nginx 单机连接数受 worker 配置与系统 `ulimit` 限制。大文件上传需调大 `client_max_body_size`。`proxy_buffering` 影响流式响应（SSE 需关闭缓冲）。日志体积大需滚动与格式化（含 `$request_time` 便于定位慢请求）。

## 10. 面试问题

1. Nginx 作为反向代理的职责？答：路由、转发、负载均衡、限流、安全头。
2. `location` 匹配规则？答：前缀最长优先、精确、正则。
3. 如何获取真实客户端 IP？答：X-Forwarded-For / `real_ip`。
4. `limit_req` 的 burst 是什么？答：允许的突发队列深度。
5. 为什么不能对所有请求重试？答：非幂等请求会重复执行。

## 11. 验收标准

示例通过；独立练习覆盖路由、转发头、健康检查、限流与安全头；能写出一份可用的 Nginx 配置片段。

## 12. 参考资料

- [Nginx 文档：ngx_http_proxy_module](https://nginx.org/en/docs/http/ngx_http_proxy_module.html)
- [Nginx 文档：ngx_http_limit_req_module](https://nginx.org/en/docs/http/ngx_http_limit_req_module.html)