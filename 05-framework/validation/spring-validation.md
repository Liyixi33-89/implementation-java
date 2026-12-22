---
title: 参数与业务校验
id: spring-validation
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-api"]
tags: ["Validation", "Bean Validation", "Groups"]
estimated_hours: 4
---

# 参数与业务校验

## 1. 学习目标

用字段级校验（必填、范围、正则）与嵌套校验收集全部错误；用分组校验区分创建/更新规则；把跨字段业务规则（库存、限购）放在业务层；能返回字段级错误列表而不是 500。

## 2. 前置知识

`eng-api`：[接口契约与输入校验](../../08-engineering/network/eng-api.md)。

## 3. 核心概念

- **Bean Validation**：`@NotNull`、`@Size`、`@Min/@Max`、`@Pattern`、`@Valid`、`@Validated`。
- **嵌套校验**：对象字段加 `@Valid` 使内部字段也校验。
- **分组校验**：`@Validated(Create.class)`，`@NotNull(groups=Create.class)`；创建组与更新组规则不同。
- **业务校验**：跨字段/跨数据（库存、限购、余额），放在 Service，不用框架注解硬塞。
- **错误响应**：字段级错误列表 `{field, code, message}`，HTTP 400 + 业务码。

## 4. 底层原理

Spring 通过 `MethodValidationPostProcessor`/`RequestResponseBodyMethodProcessor` 触发校验；BindingResult 收集 `ConstraintViolation` 列表。分组通过 `@Validated` 指定 `groups`。校验失败在进入 handler 方法前抛 `MethodArgumentNotValidException`，由 `@ControllerAdvice` 转换为统一响应。字段级注解在运行时用反射读取。

## 5. 执行流程

请求体反序列化 → `@Validated` 触发校验 → 收集全部字段错误 → 有错误则抛异常 → 全局处理返回 400 + 错误列表；无错误则进入 handler → 业务校验（库存/限购）→ 通过后执行。

## 6. 代码示例

[ValidationDemo.java](../examples/ValidationDemo.java)：必填/范围/正则校验、6 个字段同时错误全部收集、嵌套 `Address` 校验、Create/Update 分组差异、业务规则（库存不足、图书限购）、错误响应结构。

```powershell
java 05-framework/examples/ValidationDemo.java
```

期望 `PASS ValidationDemo`。

## 7. 实战练习

1. 合法请求通过；空 requestId、空 sku、quantity=0、非法手机号、空 city、非法 zip 全部报错（6 个）；
2. 嵌套 `Address` 的 city/zip 错误应被字段级报告；
3. Create 组校验 requestId 且 quantity 1..5；Update 组不校验 requestId 且 quantity 0..10；
4. 业务校验：图书限购 3 件、库存不足分别报不同错误码；
5. 返回 `{code, errors:[{field, code, message}]}` 的统一结构。

## 8. 常见问题

- 只校验最外层 DTO，嵌套对象不加 `@Valid`。
- 分组混用：`@Validated(Default.class)` 与 `Create` 的优先级容易搞错。
- 用注解校验数据库相关规则（库存）→ 把校验做成了查库。
- 校验失败返回 500 或只有一句"参数错误"（缺少字段级信息）。
- 客户端金额/价格不校验服务端规则。

## 9. 性能与风险

校验要轻量；正则要防回溯（避免嵌套量词）；错误列表要限长。`@Valid` 链过深会有反射成本。业务校验需在事务前做，避免无效请求占用连接。

## 10. 面试问题

1. `@Valid` 与 `@Validated` 的区别？答：`@Validated` 支持分组。
2. 如何做嵌套校验？答：字段加 `@Valid`。
3. 分组校验怎么用？答：`@Validated(Create.class)` + `groups`。
4. 业务校验放哪一层？答：Service。
5. 校验失败如何返回字段级错误？答：BindingResult/ConstraintViolation → 全局异常处理。

## 11. 验收标准

示例通过；独立练习覆盖字段/嵌套/分组/业务规则；能给出统一错误响应结构。

## 12. 参考资料

- [Spring 文档：Bean Validation](https://docs.spring.io/spring-framework/reference/core/validation/beanvalidation.html)
- [Jakarta Bean Validation 3.0](https://jakarta.ee/specifications/bean-validation/3.0/)