# 并发编程 / examples

[返回模块](../README.md)

[ThreadPoolDemo.java](ThreadPoolDemo.java)：有界队列、核心线程、最大线程、拒绝与退出的确定时序测试。

`java 03-concurrency/examples/ThreadPoolDemo.java`

采用 CountDownLatch 控制时序，有等待超时和 finally 关闭；不是压测，不提供吞吐量结论。[主题正文](../thread-pool/concurrency-thread-pool.md)包含独立练习和原理追问。
