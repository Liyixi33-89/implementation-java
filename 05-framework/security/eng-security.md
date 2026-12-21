---
title: 认证、权限与敏感信息
id: eng-security
category: framework
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-http", "boot-intro"]
tags: ["Security", "AuthZ", "Password"]
estimated_hours: 3
---

# 认证、权限与敏感信息

## 1. 学习目标

设计"用户只能访问自己的订单"的服务端访问规则；区分 401（未认证）与 403（越权）；密码只存哈希、日志不含明文；能写可运行的认证/鉴权校验。

## 2. 前置知识

`eng-http`：[HTTP 与 REST API](../../08-engineering/network/eng-http.md)；`boot-intro`：[Spring Boot 最小业务闭环](../spring-boot/boot-intro.md)。

## 3. 核心概念

- **认证 Authentication**：你是谁（登录、token、会话）。
- **授权 Authorization**：你能做什么（角色、资源归属）。
- **401 vs 403**：未认证 vs 已认证但无权。
- **密码存储**：加盐哈希（bcrypt/PBKDF2/Argon2），**不要 SHA-256 裸哈希**用于生产；示例 SHA-256 仅用于演示"不存明文"，生产应使用慢哈希。
- **敏感信息**：密码、token、完整手机号不写日志、不返回给客户端。

## 4. 底层原理

服务端校验 token → 得到用户身份 → 检查资源归属/权限 → 允许或 403。越权（IDOR）常见于"只按 id 查资源、不校验 owner"。日志脱敏：在记录前过滤敏感字段，而不是依赖日志框架。密码哈希加盐使相同密码产生不同哈希，防彩虹表；慢哈希提高暴力破解成本。

## 5. 执行流程

注册（校验强度 → 哈希 → 存储）→ 登录（校验哈希 → 发 token）→ 请求（解析 token → 认证 → 校验资源归属 → 允许/403）→ 审计记录（不含密文/明文密码）。

## 6. 代码示例

[SecurityDemo.java](../examples/SecurityDemo.java)：注册与密码强度、哈希存储、登录成功/失败、无 token 401、越权 403、本人允许、审计日志不含明文密码。

```powershell
java 05-framework/examples/SecurityDemo.java
```

期望 `PASS SecurityDemo`。示例用 SHA-256 演示"不存明文"，生产应换慢哈希。

## 7. 实战练习

设计用户订单访问规则：
1. 注册：密码长度 ≥ 8，重复用户拒绝，只存哈希；
2. 登录：错误密码失败且日志不含明文；
3. 访问订单：无 token → 未认证；非本人 → 越权；本人 → 允许；
4. 审计：记录 ALLOWED/FORBIDDEN/UNAUTHENTICATED，不含密码；
5. 说明为什么不能用 `SHA-256` 裸哈希存密码（生产）。

## 8. 常见问题

- 只按 id 查订单不校验 owner → IDOR 越权。
- 把 401 和 403 混用。
- 日志打印请求体/密码/token。
- 密码用 MD5/SHA-256 裸哈希 → 可被彩虹表/暴力破解。
- 前端隐藏按钮当作权限控制——服务端仍要校验。

## 9. 性能与风险

慢哈希（bcrypt）有计算成本，登录接口需限流防暴力破解；token 要有过期时间与撤销机制；越权访问不泄露资源是否存在（403 或 404 按约定统一）。密码重置、短信验证码也需防枚举与重放。

## 10. 面试问题

1. 认证与授权的区别？答：身份确认 vs 权限判定。
2. 401 与 403 的区别？答：未认证 vs 已认证无权。
3. 密码怎么存？答：加盐慢哈希（bcrypt/Argon2）。
4. 什么是 IDOR？答：不校验资源归属导致越权。
5. 如何防日志泄露？答：脱敏、不打敏感字段、集中审计。

## 11. 验收标准

示例通过；独立练习覆盖注册/登录/401/403/审计；能说明慢哈希与日志脱敏要求。

## 12. 参考资料

- [OWASP Authentication Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html)
- [OWASP IDOR](https://cheatsheetseries.owasp.org/cheatsheets/Insecure_Direct_Object_Reference_Prevention_Cheat_Sheet.html)