---
title: 接口契约与输入校验
id: eng-api
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-http", "java-exceptions"]
tags: ["API", "Validation", "Idempotency"]
estimated_hours: 2
---

# 接口契约与输入校验

## 1. 学习目标

定义创建订单 DTO 与错误码表；在服务端做完整校验（不信任客户端金额）；明确重复请求行为（同键同参回放、同键异参冲突）；能写可运行的校验逻辑。

## 2. 前置知识

`eng-http`：[HTTP 与 REST API](eng-http.md)；`java-exceptions`：[异常设计与资源关闭](../../01-java-core/exceptions/java-exceptions.md)。

## 3. 核心概念

- **DTO**：入参与领域对象分离；只接收允许客户端提供的字段。
- **错误码**：稳定、可枚举、分段（如 4xx 参数、409 冲突、5xx 内部）。
- **请求指纹**：对规范化参数做哈希/拼接，用于识别"同键不同参"。
- **幂等语义**：同 `requestId` + 同指纹 → 回放原结果；同 `requestId` + 不同指纹 → 409 冲突；不同 `requestId` → 新请求。
- **服务端事实**：金额、价格、库存一律由服务端计算。

## 4. 底层原理

客户端输入不可信：价格、折扣、用户 ID 都可能被篡改。DTO 只声明可写字段，金额由服务端根据 SKU 价格与数量计算；校验失败在进入业务事务前返回；幂等判断要先于业务执行，且指纹必须覆盖所有影响结果的参数（遗漏数量就会把不同请求误判为回放）。

## 5. 执行流程

请求 → 反序列化 DTO → 校验（空/长度/范围/枚举）→ 幂等检查（requestId + 指纹）→ 业务计算（服务端价格）→ 落库/返回。失败返回对应错误码，不进入事务。

## 6. 代码示例

[ApiDemo.java](../examples/ApiDemo.java)：`CreateOrderRequest` 校验、客户端金额被忽略、`requestId` 同参回放、异参 409、未知 SKU 404。

```powershell
java 08-engineering/examples/ApiDemo.java
```

期望 `PASS ApiDemo`。

## 7. 实战练习

定义 `CreateOrderRequest(requestId, sku, quantity, ...)`：
1. 校验 `requestId` 非空且 ≤64；`quantity` 1..5；`sku` 存在；
2. 客户端传入的金额字段必须被忽略，断言服务端计算金额正确；
3. 同 `requestId` 同参数 → 回放原订单号且不新增订单；
4. 同 `requestId` 不同参数 → 409 `REQUEST_CONFLICT`；
5. 写出错误码表（至少 5 个）。

## 8. 常见问题

- 直接把请求体映射成实体，客户端可写入非授权字段（如 `userId`、`amount`）。
- 指纹只包含部分参数：改了数量仍被当作重放。
- 校验失败后仍进入事务/消耗库存。
- 错误码是字符串拼出来的，前后端不一致。
- 同一 `requestId` 被当成"一定成功"，忽略指纹冲突。

## 9. 性能与风险

校验要轻量且尽早失败；指纹计算用规范化字符串（金额用字符串形式，避免浮点）。安全：不返回内部异常堆栈；敏感字段不落日志；幂等记录需有 TTL/清理策略；限制请求体大小与嵌套深度防 DoS。

## 10. 面试问题

1. 为什么不能信任客户端金额？答：可被篡改，服务端需按价格表计算。
2. 幂等键与请求指纹的关系？答：键标识请求，指纹识别同键不同参。
3. 校验放在哪一层？答：入口 DTO 校验 + 领域不变量双保险。
4. 错误码怎么设计？答：稳定、分段、可枚举、文档化。
5. 重复请求应该返回什么？答：同参回放原结果；异参 409 冲突。

## 11. 验收标准

示例通过；独立练习覆盖 5 项校验、金额不可信、回放与冲突；能写出错误码表。

## 12. 参考资料

- [RFC 9110 状态码](https://www.rfc-editor.org/rfc/rfc9110.html#name-status-codes)
- [OWASP Input Validation](https://cheatsheetseries.owasp.org/cheatsheets/Input_Validation_Cheat_Sheet.html)