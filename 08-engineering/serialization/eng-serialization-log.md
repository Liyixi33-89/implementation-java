---
title: JSON 序列化与日志体系
id: eng-serialization-log
category: engineering
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-http"]
tags: ["Jackson", "JSON", "Logging", "Serialization"]
estimated_hours: 4
---

# JSON 序列化与日志体系

## 1. 学习目标

指出 JSON 序列化常见陷阱（雪花 ID 超出 JS 安全整数精度、时间格式与时区歧义、日期/枚举反序列化）；能配置日志体系（格式化、异步、traceId、敏感字段脱敏、滚动），区分日志级别与场景。

## 2. 前置知识

`eng-http`：[HTTP 与 REST API](../network/eng-http.md)。

## 3. 核心概念

- **JS 安全整数**：JavaScript `Number` 安全整数上限 `2^53 - 1 = 9007199254740991`；64 位雪花 ID（如 `1823456789012345678`）直接输出为 JSON number 会在前端丢精度。
- **解法**：后端将 `Long`/雪花 ID 序列化为字符串（Jackson `@JsonSerialize(using = ToStringSerializer.class)` 或在字段上配置），或前端用 `json-bigint` 解析。
- **时间字段**：统一 ISO-8601 带时区字符串（`2023-11-14T22:13:20Z`）或明确约定 UTC 毫秒数；避免 `java.util.Date` 默认格式依赖时区与 `SimpleDateFormat` 非线程安全。
- **枚举/多态序列化**：枚举按 `code`（不是 `name`）与前端约定；多态类型开启默认类型时会带来反序列化 gadget 风险，应配合白名单。
- **日志框架**：SLF4J 门面 + Logback 实现；占位符 `log.info("order {} created", id)` 而非字符串拼接；`traceId` 放 MDC 并在线程池传递。
- **异步日志**：`AsyncAppender` 提升吞吐，但队列满丢弃策略要显式；避免业务线程被 I/O 阻塞。
- **脱敏**：手机号/token/密码在日志落地前统一脱敏；不要依赖业务方自觉。
- **日志级别**：ERROR（需人工介入）、WARN（异常但可自愈）、INFO（关键业务状态变更）、DEBUG（排查用，生产默认关）。

## 4. 底层原理

Jackson 序列化 `Long` 时用 `toString` 输出数字字面量；当数值超过 JS 安全整数上限，前端 `JSON.parse` 会把 `1823456789012345678` 变成 `1823456789012345700`（双精度浮点表示），导致 ID 对不上。序列化为字符串是后端可控的稳妥做法。`SimpleDateFormat` 内部使用可变 `Calendar`，多线程共享会互相污染，应改用 `DateTimeFormatter`（不可变、线程安全）。日志异步化通过有界队列解耦业务线程与磁盘 I/O；队列满时若阻塞业务线程会放大延迟，因此要在丢弃/降级策略里明确取舍。脱敏放在日志输出边界（Appender/Encoder 或统一封装）比散落在业务代码更可靠。

## 5. 执行流程

DTO 序列化：对象 → 统一 ID 转字符串 → 时间转 ISO-8601 → 忽略 null/按需 → 输出 JSON。日志：业务打日志（占位符 + traceId）→ 日志边界统一脱敏 → 异步队列 → 落盘（按大小/时间滚动）。

## 6. 代码示例

[JsonLogDemo.java](../examples/JsonLogDemo.java)：超安全范围的长整型 ID 序列化为字符串、ISO-8601 时间序列化、手机号/密码/token 脱敏、异步日志队列满丢弃计数、落盘前统一脱敏、反序列化类型白名单。

```powershell
java 08-engineering/examples/JsonLogDemo.java
```

期望 `PASS JsonLogDemo`。示例为规则模拟，未引入 Jackson/Logback 依赖。

## 7. 实战练习

1. 给一个订单 DTO 增加 `orderId`（雪花 ID）与 `createdAt`（毫秒时间戳），输出后检查 `orderId` 是否为字符串、时间是否为 ISO-8601；
2. 在 `maskSensitive` 中增加邮箱（保留首字母与域名）与身份证（保留前 3 后 4）掩码；
3. 说明为什么"每个方法里各自拼日志字符串"不如在日志输出边界统一脱敏；
4. 配置一个 Logback `AsyncAppender`（含队列大小与丢弃策略）并说明其风险。

## 8. 常见问题

- **雪花 ID 直接返回 number**：前端拿到后 ID 末位精度丢失，查不到订单。
- **`SimpleDateFormat` 当静态/成员变量共享**：多线程解析结果错乱。
- **日志里打印 `toString()` 整个对象**：可能包含密码/token 等敏感字段。
- **用 `log.info("x=" + x)` 字符串拼接**：即使日志级别关闭也先拼接，浪费 CPU。
- **开启 Jackson 默认多态类型**：反序列化任意类导致安全漏洞。

## 9. 性能与风险

异步日志吞吐高但有丢日志风险（队列满）；关键审计日志应同步或另设可靠通道。日志过大影响磁盘与检索，要按大小/时间滚动并限制保留份数。时间格式化器应复用不可变 `DateTimeFormatter`。JSON 大字段（如二进制/base64）应避免放在日志里。

## 10. 面试问题

1. 为什么雪花 ID 要序列化为字符串？
   - 答题要点：超过 JS 安全整数 `2^53-1`，前端数字解析会丢低位精度。
2. 时间字段用什么格式传递？
   - 答题要点：ISO-8601 带时区字符串或明确 UTC 毫秒；用线程安全的 `DateTimeFormatter`。
3. 异步日志会丢吗？如何取舍？
   - 答题要点：有界队列满按策略丢弃并计数；高吞吐日志可异步，关键审计应同步/可靠。
4. 日志脱敏应放在哪一层？
   - 答题要点：日志输出边界统一处理，而非散落在业务代码。

## 11. 验收标准

示例 `JsonLogDemo.java` 通过；独立练习能指出并修复雪花 ID 精度、时间格式与脱敏问题；能说出日志级别与异步日志取舍。

## 12. 参考资料

- [Jackson 文档：ToStringSerializer](https://github.com/FasterXML/jackson-databind/wiki/Serialization-features)
- [Logback 文档：AsyncAppender](https://logback.qos.ch/manual/appenders.html#AsyncAppender)
- [RFC 3339：日期时间格式](https://www.rfc-editor.org/rfc/rfc3339)
