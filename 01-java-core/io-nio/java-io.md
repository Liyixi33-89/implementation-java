---
title: 文件 IO 与字符编码
id: java-io
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-exceptions"]
tags: ["Java", "I/O", "UTF-8", "BufferedReader"]
estimated_hours: 3
---

# 文件 IO 与字符编码

## 1. 学习目标

用流式方式读写 UTF-8 CSV（中文、空行、错误行都能正确处理）；用 try-with-resources 保证关闭；区分字节流与字符流、`IOException` 的常见子类型与失败语义。

## 2. 前置知识

`java-exceptions`：[异常设计与资源关闭](../exceptions/java-exceptions.md)。需要理解 try-with-resources 与异常链。

## 3. 核心概念

- **字节流** `InputStream/OutputStream` 处理原始字节；**字符流** `Reader/Writer` 处理字符并做编码转换。
- **编码**：UTF-8 中一个中文占 3 字节；`Charset` 显式指定，不依赖平台默认编码。
- **缓冲**：`BufferedReader/BufferedWriter` 减少系统调用次数。
- **`IOException` 子类型**：`NoSuchFileException`（文件不存在）、`AccessDeniedException`（权限）、`MalformedInputException`（编码错误）。
- **关闭**：`try-with-resources` 逆序关闭，异常进 suppressed（见 `java-exceptions`）。

## 4. 底层原理

`FileInputStream` 调用操作系统 read 系统调用读取字节；`InputStreamReader` 用 `CharsetDecoder` 把字节解码为 `char`，并处理跨块的多字节字符（缓冲区需足够大，否则一个 UTF-8 字符可能被拆在两个缓冲区之间）。`BufferedReader` 维护内部字符缓冲（默认 8K），`readLine` 按行切分。`Files.newBufferedReader(path, charset)` 是 JDK 7+ 推荐写法。

## 5. 执行流程

打开文件（`Files.newBufferedReader`）→ 逐行 `readLine` → 跳过空行 → 拆分与校验 → 处理或收集 → try-with-resources 关闭。文件不存在时在打开阶段抛 `NoSuchFileException`；编码不匹配在读取阶段抛 `MalformedInputException`。

## 6. 代码示例

[IoDemo.java](../examples/IoDemo.java)：UTF-8 写入/读取中文、空行跳过、文件不存在 `NoSuchFileException`、列数错误拒绝、字节与字符编码差异、临时文件清理。

```powershell
java 01-java-core/examples/IoDemo.java
```

期望 `PASS IoDemo`。

## 7. 实战练习

实现 `readCsv(Path)`：每行 `name,quantity`，要求：
1. 支持中文（UTF-8）与空行跳过；
2. 文件不存在抛 `NoSuchFileException` 并带上路径；
3. 列数不对或数量非数字抛 `IllegalArgumentException` 并指出行号；
4. 写出 `quantity` 为 0、负数、超大数三个边界用例；
5. 资源必须 try-with-resources 关闭。

## 8. 常见问题

- 不指定编码会使用平台默认编码（Windows 可能是 GBK），跨平台读中文乱码。
- `FileReader` 默认编码，应改用 `Files.newBufferedReader(path, StandardCharsets.UTF_8)`。
- 用 `Files.readAllLines` 读大文件会把全部内容读入内存；流式处理用 `BufferedReader`。
- 空行不是错误，但要注意 `readLine` 对末尾空行的行为。
- 写入时忘记 `close`/`flush` 会丢数据。

## 9. 性能与风险

`BufferedReader` 避免每次读一个字符一次系统调用；处理大文件不要 `readAllLines`。`write` 大量小片段时用 `BufferedWriter` 或 `StringBuilder` 合并。路径拼接用 `Path.resolve`，不要字符串拼接（避免 `..` 与绝对路径注入）。外部文件路径来自用户时不能直接访问任意位置。

## 10. 面试问题

1. 字节流与字符流的区别？答：字节流处理原始字节；字符流做编码转换。
2. 为什么读取中文会乱码？答：编码不一致，需显式 UTF-8。
3. `Files.readAllLines` 的适用场景？答：小文件；大文件用流式。
4. `NoSuchFileException` 与 `FileNotFoundException` 的关系？答：前者是 NIO.2 的 IOException 子类，后者是旧的 FileNotFoundException。
5. 如何保证资源关闭与异常不丢失？答：try-with-resources。

## 11. 验收标准

示例通过；独立练习覆盖中文、空行、文件不存在、非法行与关闭；能解释编码与流式原则。

## 12. 参考资料

- [JDK 21 Files](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/file/Files.html)
- [JDK 21 StandardCharsets](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/charset/StandardCharsets.html)