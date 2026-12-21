---
title: Path、Files 与 NIO 模型
id: java-nio
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-io"]
tags: ["Java", "NIO", "ByteBuffer", "Selector"]
estimated_hours: 3
---

# Path、Files 与 NIO 模型

## 1. 学习目标

用 `Path`/`Files` 做文件操作；能读写 `ByteBuffer` 并说清 `position/limit/capacity` 与 `flip/clear` 状态；能区分阻塞 IO、非阻塞 IO（Selector 多路复用）与异步 IO，不把"非阻塞"当"异步"。

## 2. 前置知识

`java-io`：[文件 IO 与字符编码](java-io.md)。需要理解流、缓冲与 `IOException`。

## 3. 核心概念

- **Path**：路径抽象，`resolve/normalize/relativize` 优于字符串拼接。
- **Files**：`readString/writeString/newBufferedReader/move/delete/walk`。
- **ByteBuffer**：`capacity`（容量）、`position`（当前读写位置）、`limit`（可达上限）。
- **flip / clear**：写模式 → 读模式（`position=0, limit=原 position`）；读模式 → 写模式（`position=0, limit=capacity`）。
- **Selector**：一个线程监听多个 `SelectableChannel` 的就绪事件（`OP_READ`/`OP_WRITE`/`OP_ACCEPT`）。
- **非阻塞 ≠ 异步**：非阻塞通道立即返回（可能返回 0），需要 Selector 轮询或线程循环；异步 NIO（`AsynchronousFileChannel`/`AsynchronousSocketChannel`）才由回调/`Future` 通知完成。

## 4. 底层原理

`FileChannel` 是阻塞通道，`configureBlocking(false)` 只对 `SelectableChannel`（`SocketChannel`/`ServerSocketChannel`/`DatagramChannel`）有效。NIO 的核心是"就绪通知"：Selector 通过操作系统多路复用（epoll/kqueue/select）得知通道可读写，单线程即可处理大量连接。`ByteBuffer` 的读写都基于 position 推进，忘记 flip 会出现"读到空数据"或"读不到新数据"。`MappedByteBuffer` 通过 mmap 把文件映射到内存，避免用户态拷贝。

## 5. 执行流程

Selector 流程：创建 `ServerSocketChannel` → `bind` → `configureBlocking(false)` → 向 `Selector` 注册 `OP_ACCEPT` → `select()` 阻塞等待就绪 → 遍历 `selectedKeys` 处理 → `key.remove()` → 再次 select。

## 6. 代码示例

[NioDemo.java](../examples/NioDemo.java)：`Files`/`Path` 读写、`ByteBuffer` 状态（put → flip → get → clear）、`FileChannel` 读取、`ServerSocketChannel` + `SocketChannel` + `Selector` 本地回环读事件、`MappedByteBuffer` 映射读取。

```powershell
java 01-java-core/examples/NioDemo.java
```

期望 `PASS NioDemo`。Windows 上映射文件可能无法立即删除（GC 释放时机），示例容忍残留并打印提示。

## 7. 实战练习

1. 用 `ByteBuffer` 写 `"hello"` 并 `flip` 读出，断言 `position/limit` 变化；
2. 用 `FileChannel` 复制一个小文件，断言内容一致；
3. 写一个本地回环的 `ServerSocketChannel` + `Selector`，客户端写 `"ping"`，服务端通过 `OP_READ` 读到；
4. 用一句话说明"非阻塞 IO 与异步 IO 的区别"（写进注释）。

## 8. 常见问题

- 写 `ByteBuffer` 后忘记 `flip` 就读 → `limit` 还指向容量，读不到数据。
- 读完后忘记 `clear`/`compact` 就继续写 → 覆盖未读数据或 `BufferOverflowException`。
- `FileChannel.configureBlocking(false)` 不存在（`FileChannel` 不是 `SelectableChannel`）。
- 用 `Files.readAllBytes` 读大文件会 OOM。
- `MappedByteBuffer` 在 Windows 上释放前无法删除文件，不要依赖映射文件的删除时机。

## 9. 性能与风险

NIO 适合连接数多、单连接数据量小的场景（Netty/Tomcat NIO 的基础）；简单文件读写用 `Files` 更清晰。`Selector.select()` 无超时会永久阻塞，需设超时或正确关闭。`MappedByteBuffer` 映射大文件会占用虚拟内存，映射过多可能导致系统级问题。

## 10. 面试问题

1. 阻塞 IO、非阻塞 IO、异步 IO 的区别？答：是否立即返回、是否由调用方轮询、完成是否通知。
2. `ByteBuffer` 三个指针与 `flip/clear`？答：capacity/position/limit；flip 切读、clear 切写。
3. Selector 有什么作用？答：单线程多路复用监听通道就绪事件。
4. `Path` 与 `File` 的区别？答：Path 更现代的不可变抽象，配合 Files。
5. NIO 为什么适合高并发？答：少量线程管理大量连接，避免线程阻塞。

## 11. 验收标准

示例通过；独立练习覆盖 Buffer 状态、Selector 读事件与一次复制；能说清非阻塞与异步的区别。

## 12. 参考资料

- [JDK 21 ByteBuffer](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/ByteBuffer.html)
- [JDK 21 Selector](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/Selector.html)