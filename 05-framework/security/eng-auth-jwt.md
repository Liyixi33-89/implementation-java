---
title: JWT、RBAC 与 Web 攻击防护
id: eng-auth-jwt
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-security", "eng-http"]
tags: ["JWT", "RBAC", "CORS", "CSRF", "XSS"]
estimated_hours: 4
---

# JWT、RBAC 与 Web 攻击防护

## 1. 学习目标

说清 JWT 的结构（header.payload.signature）与无状态校验的边界（无法自然失效、需短 TTL + 吊销名单）；能设计 RBAC 角色-权限-资源归属判定；区分 CORS、CSRF、XSS、SQL 注入的成因与防线。

## 2. 前置知识

`eng-security`：[认证、权限与敏感信息](eng-security.md)；`eng-http`：[HTTP 与 REST API](../../08-engineering/network/eng-http.md)。

## 3. 核心概念

- **JWT 三段结构**：`Base64Url(header).Base64Url(payload).signature`；payload 仅 Base64 编码（**不是加密**），不可放敏感数据。
- **无状态校验**：服务端用密钥验签 + 校验 `exp`/`nbf`/`iat`/`iss`/`aud`，无需查库；代价是无法主动失效。
- **主动吊销**：短 TTL（如 15 分钟）+ 刷新令牌，或维护 `jti` 黑名单/版本号。
- **RBAC**：用户 → 角色 → 权限；判定 = 有权限 且（资源归属本人 或 管理员）。
- **CORS**：浏览器跨域资源共享，是**服务端下发的白名单策略**而非安全屏障；不要 `Access-Control-Allow-Origin: *` 配 `credentials`。
- **CSRF**：诱导已登录用户的浏览器向目标站发请求；防线为 SameSite Cookie、CSRF Token、校验 Origin/Referer、非简单请求头。
- **XSS**：注入脚本在页面执行；防线为输出编码、富文本白名单清洗、CSP、`HttpOnly` Cookie。
- **SQL 注入**：一律参数化查询（`PreparedStatement`），拼接 SQL 是根因。

## 4. 底层原理

JWT 的签名（HMAC 或 RSA/EC）只保证**完整性**与**签发者身份**，不保证机密性。验签必须使用恒定时间比较（防时序攻击），并严格校验算法字段（拒绝 `alg: none` 或降级到 HMAC 的算法混淆攻击）。因为服务端不存会话，签发出的 token 在 `exp` 前都有效——注销、改密、封号要么等过期，要么维护黑名单或用户 `token_version`。RBAC 的判定顺序很重要：先认证（401）再授权（403）；资源归属检查要放在权限检查之后或作为组合条件，否则管理员会被误拦或越权放行。CORS 只约束浏览器脚本读取响应，不能阻止服务端直接调用；CSRF 利用的是**浏览器自动携带 Cookie** 的特性，因此 Cookie 场景必须防护，而 Bearer Token 放 Authorization 头（不自动携带）天然规避大部分 CSRF。

## 5. 执行流程

登录成功 → 签发 JWT（含 `sub`/`jti`/`exp`，payload 不放敏感字段）→ 客户端携带 `Authorization: Bearer` → 网关/过滤器验签 + 校验过期 + 查吊销 → 解析身份与角色 → 授权判定（权限 + 归属）→ 通过则执行业务，失败返回 401/403。

## 6. 代码示例

[AuthzJwtDemo.java](../../08-engineering/examples/AuthzJwtDemo.java)：HS256 签发与验签、过期拒绝、篡改 payload 验签失败、`jti` 黑名单吊销、RBAC 权限判定、资源归属（本人可访问/非本人 403/管理员直通）、会话 vs JWT 取舍。

```powershell
java 08-engineering/examples/AuthzJwtDemo.java
```

期望 `PASS AuthzJwtDemo`。示例为手写简化实现，生产应使用成熟库（如 Nimbus JOSE + JWT / Spring Security）。

## 7. 实战练习

1. 为 `AuthzJwtDemo` 增加 `nbf`（生效时间）校验并将过期时间改为可通过参数注入；
2. 设计 RBAC 表结构：`user_role`、`role_permission`、`permission`，写出三张表的主键与索引；
3. 构造一个伪造 `alg: none` 的 token，验证校验器应直接拒绝；
4. 说明：若把 JWT 放在 `localStorage` 与放在 `HttpOnly Cookie` 各有什么风险（XSS vs CSRF）。

## 8. 常见问题

- **把用户权限/敏感信息塞进 JWT payload**：payload 只是 Base64，任何拿到 token 的人都能解码读取。
- **JWT 过期时间设数天**：无法主动失效，一旦泄露长期有效。
- **只验签不校验 `exp`/`aud`/`iss`**：过期或跨系统 token 仍被接受。
- **`CORS` 配成 `*` 且允许 `credentials`**：浏览器会拒绝，且等于放开跨域读取。
- **只在 Cookie 里放身份且不做 CSRF 防护**：任意站点可诱导用户发起操作。

## 9. 性能与风险

JWT 无状态校验省去每次查会话存储（数据库/Redis）的往返，适合水平扩展；但吊销名单需查黑名单（一次 Redis 查询），要在"无状态"与"可撤销"之间权衡。RBAC 权限判定若每次查库应缓存。登录接口要做限流防止暴力破解，密码错误信息不要区分"用户不存在"与"密码错误"。

## 10. 面试问题

1. JWT 为什么无法主动失效？如何解决？
   - 答题要点：无状态签名在 `exp` 前始终有效；解法是短 TTL + 刷新令牌、`jti` 黑名单，或用户级 `token_version` 字段。
2. CORS 能防 CSRF 吗？为什么？
   - 答题要点：CORS 是浏览器读取响应的策略，不阻止跨站请求发出；Cookie 凭证场景需 SameSite + CSRF Token + Origin 校验。
3. XSS 与 CSRF 的区别与各自防线？
   - 答题要点：XSS 是在页面注入脚本执行（输出编码/清洗/CSP）；CSRF 是借用户已登录 Cookie 发请求（SameSite/CSRF Token/头校验）。
4. RBAC 与资源归属校验如何组合才不出漏洞？
   - 答题要点：先认证（401）、再校验权限（403）、最后校验资源归属（403）；管理员直通需显式权限而非跳过认证。

## 11. 验收标准

示例 `AuthzJwtDemo.java` 通过；独立练习覆盖过期/篡改/吊销与 RBAC 归属判定；能区分四种 Web 攻击的防线。

## 12. 参考资料

- [RFC 7519：JSON Web Token](https://www.rfc-editor.org/rfc/rfc7519.html)
- [OWASP Cheat Sheet Series](https://cheatsheetseries.owasp.org/)
