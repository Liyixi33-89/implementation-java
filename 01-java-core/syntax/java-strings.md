---
title: String 与字符串处理
id: java-strings
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-types"]
tags: ["Java", "String", "StringBuilder"]
estimated_hours: 2
---

# String 与字符串处理

## 1. 学习目标

区分引用相等 `==` 与内容相等 `equals`；正确处理 `split(regex, limit)` 的尾部空串；在循环与条件拼接中正确使用 `StringBuilder`；掌握日志脱敏与按 Unicode 代码点（code point）安全截断。

## 2. 前置知识

`java-types`：[类型、数值与转换](java-types.md)。

## 3. 核心概念

- **不可变性（Immutability）**：`String` 的底层数组与哈希缓存均不可被外部修改，天然线程安全、可安全作为 `HashMap` 键与常量池共享对象。
- **紧凑字符串（Compact Strings）**：JDK 9 起底层从 `char[]` 改为 `byte[] value` + `byte coder`（`LATIN1 = 0` 单字节，`UTF16 = 1` 双字节），纯英文与数字字符串内存减半。
- **`split(regex, limit)`**：`limit = 0`（单参默认行为）会丢弃末尾全部空串；`limit = -1` 保留全部空分段；`limit > 0` 最多切分 `limit` 段。
- **`StringBuilder` vs `StringBuffer`**：前者非线程安全但无锁开销（单线程首选）；后者方法带 `synchronized` 锁，现代本地拼接几乎无需使用。

## 4. 底层原理

字符串常量表达式（例如 `"a" + "b"`）在编译期折叠为可共享的常量。JDK 9+ 的 `javac` 通常用 `invokedynamic` 和 `StringConcatFactory` 处理含变量的单条拼接表达式；不保证一定分配某种中间对象。循环里反复执行 `s += item` 通常反复复制已经增长的前缀；如果每次追加长度接近，累计复制可能达到二次量级。循环外建一个 `StringBuilder` 可以避免反复重建前缀。

`char` 是 UTF-16 代码单元。辅助平面代码点占两个代码单元，按 `substring` 索引截断可能切断代理对。按代码点截断能保住代理对，但不保证保留由多个代码点组成的用户可见字符。

## 5. 执行流程

1. 接收外部文本后先判 `null` 与上限长度（防止超大文本或恶意正则回溯耗尽 CPU）。
2. 按需分割或规范化（注意 `split` 的 `limit` 与正则表达式是否需要 `Pattern.quote` 转义）。
3. 组合拼接在循环外创建单一 `StringBuilder`。
4. 写日志或对外展示前执行统一脱敏与按 `codePointCount`/`offsetByCodePoints` 安全截断。

## 6. 代码示例

[StringDemo.java](../examples/StringDemo.java)：演示不可变性、`==` 与 `equals` 对比、`split` 带与不带 `-1` 的差异、循环 `StringBuilder` 拼接以及日志脱敏。

```powershell
java 01-java-core/examples/StringDemo.java
```

期望输出 `PASS StringDemo`。

## 7. 实战练习

实现日志脱敏截断工具 `sanitize(String raw, int maxCodePoints)`：
- 手机号保留前 3 后 4（中间用 `****` 替换），邮箱保留首字符与 `@` 后域名；
- 超过 `maxCodePoints` 时按 Unicode 代码点安全截断并追加 `...[truncated]`；
- 覆盖用例：`null`、空串、长度不足的手机号、正常文本以及在截断边界恰好落在一个 Emoji 代理对中间的场景。

## 8. 常见问题

- **`split(",")` 丢末尾字段**：解析 CSV `"a,b,"` 时默认返回长度为 2，漏掉第 3 列，应显式传 `split(",", -1)`。
- **直接对用户输入调用 `String.intern()`**：常量池底层哈希表大小固定且受 GC 回收频率影响，对不受控请求 ID 调用 `intern` 易引起堆/字符串表膨大与卡顿。
- **`split(".")` 返回空数组**：`split` 的第一参数是正则表达式，`.` 匹配任意字符，按字面点分隔应写 `"\\."` 或 `Pattern.quote(".")`。
- **拿 `substring` 截含 Emoji 昵称写入 MySQL**：截出半个代理对后写入 `utf8mb4` 列会直接报错。

## 9. 性能与风险

日志打印未脱敏的密码、token、身份证或完整手机号是高危合规与安全事故；带有嵌套量词的复杂正则（如 `(a+)+`）面对特殊输入会出现指数级回溯（ReDoS），接口入参校验正则应保持简单确定并限制输入最大长度。

## 10. 面试问题

1. `String` 为什么被设计为不可变？
   - 答题要点：安全性（类加载/网络路径/凭证不可被篡改）、字符串常量池共享前提、`hashCode` 可缓存（适合做 `HashMap` 键）、天然线程安全。
2. `==` 与 `equals` 的区别是什么？`"a" + "b" == "ab"` 为何为 true，而变量拼接为 false？
   - 答题要点：比较引用地址 vs 内容；编译期常量折叠共用常量池同一实例，运行期动态拼接在堆上生成新 `String` 对象。
3. 为什么循环里禁止写 `s += item`，JDK 9+ 的字符串拼接优化解决它了吗？
   - 答题要点：`StringConcatFactory` 只优化单行多参数拼接，循环体跨迭代仍每次拷贝生成新对象，总复杂度 $O(N^2)$；应显式在循环外建 `StringBuilder`。
4. `split(",")` 与 `split(",", -1)` 区别？以及 `intern()` 的使用风险？
   - 答题要点：尾部空串裁剪行为不同；外部输入调 `intern` 导致常量池膨胀与锁竞争。

## 11. 验收标准

示例 `StringDemo.java` 通过；独立练习五类边界全覆盖（含代理对截断）；能讲清紧凑字符串与 `StringConcatFactory` 的适用范围。

## 12. 参考资料

- [JDK 21 String](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html)
- [JDK 21 StringBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/StringBuilder.html)
