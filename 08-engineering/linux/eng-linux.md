---
title: Linux 日志与进程诊断
id: eng-linux
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: []
tags: ["Linux", "Diagnostics", "Logs"]
estimated_hours: 3
---

# Linux 日志与进程诊断

## 1. 学习目标

用只读命令定位端口占用、目录占用、日志错误 Top N 与进程问题；知道每个命令的含义与环境限制；在隔离环境演练，不破坏主机。

## 2. 前置知识

无前置主题 ID。需要会基本命令行。

## 3. 核心概念

- **日志分析**：`grep`、`tail -f`、`grep -c`、`awk`、`sort | uniq -c`。
- **资源查看**：`top`、`ps -ef`、`free -h`、`df -h`、`du -sh`。
- **端口/连接**：`ss -lntp`、`netstat -tunlp`。
- **JVM 诊断**：`jstack`、`jmap`、`jstat`。
- **只读优先**：先观察再操作；不在生产执行 `kill -9`、删除数据目录。

## 4. 底层原理

`df` 看文件系统使用量，`du` 按目录汇总；"df 满但 du 不满"常见于已删除但仍被进程持有句柄的文件。`ss`/`netstat` 读取内核 socket 表。`top` 的 CPU 占用可到线程级（`top -Hp`）再映射到 `jstack` 线程栈。权限：`sudo`/root 才能看到其他用户进程与端口；Windows 下命令不同。

## 5. 执行流程

现象（慢/报错/端口不通）→ 只读观察（`df/du/free/top/ss`）→ 缩小范围（`grep/tail`）→ 定位进程/线程 → 记录证据 → 隔离环境复现。

## 6. 代码示例

[LinuxDemo.java](../examples/LinuxDemo.java)：日志解析与错误 Top N、本地端口绑定检测、临时目录递归统计与清理、关键字过滤计数、占用排序。

```powershell
java 08-engineering/examples/LinuxDemo.java
```

期望 `PASS LinuxDemo`。示例用 Java 模拟命令语义，可在 Windows 运行，不调用真实系统命令。

## 7. 实战练习

在隔离环境（容器或本机受限目录）完成：
1. 统计一份日志中 ERROR 的 Top 3 消息；
2. 查出占用某端口的进程（`ss -lntp`）；
3. 找出占用最大的 3 个目录（`du -sh * | sort -h | tail`）；
4. 解释 `df -h` 与 `du -sh` 不一致的可能原因；
5. 写一份只读诊断命令清单（不包含破坏性命令）。

## 8. 常见问题

- 在 Windows 上找 Linux 命令——环境不同需说明。
- `df` 和 `du` 结果不一致就以为磁盘有问题（已删除文件仍被进程占用）。
- 直接 `kill -9` 生产进程导致数据损坏。
- 日志无时间/TraceId 无法定位。
- 权限不足看不到端口/进程，误判"没有占用"。

## 9. 性能与风险

大文件 `grep`/`du` 会占 IO/CPU，先在小范围试；不要在业务高峰跑全盘扫描。诊断命令要记录执行时间与输出，避免只凭印象。涉及删除/重启/改配置必须先在隔离环境验证，并有回滚方案。

## 10. 面试问题

1. CPU 高怎么排查？答：`top` → `top -Hp` → 线程 id 转十六进制 → `jstack`。
2. 端口被占用怎么查？答：`ss -lntp` / `netstat -tunlp`。
3. 磁盘满但 du 看不出怎么办？答：检查已删除仍被进程占用的文件（`lsof`）。
4. 如何看日志 Top 错误？答：`grep ERROR | sort | uniq -c | sort -nr | head`。
5. 为什么不直接 kill -9？答：可能丢数据/损坏状态。

## 11. 验收标准

示例通过；独立练习有端口、目录与日志的真实输出；能说明命令含义与限制。

## 12. 参考资料

- [Linux man pages](https://man7.org/linux/man-pages/)
- [JDK 21 jstack](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jstack.html)