---
title: 容器与 Compose
id: eng-docker
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-linux"]
tags: ["Docker", "Compose", "Image"]
estimated_hours: 4
---

# 容器与 Compose

## 1. 学习目标

说清镜像分层与构建缓存、多阶段构建；知道容器生命周期与可写层；会用 Compose 编排多服务（`depends_on` + healthcheck）；知道容器内存与 JVM 堆的关系（`MaxRAMPercentage`）。

## 2. 前置知识

`eng-linux`：[Linux 日志与进程诊断](../linux/eng-linux.md)。

## 3. 核心概念

- **镜像**：只读分层；每条 Dockerfile 指令一层；指令/COPY 源变化导致该层及之后缓存失效。
- **容器**：镜像 + 可写层 + 进程；生命周期 CREATED → RUNNING → EXITED → REMOVED。
- **多阶段构建**：构建阶段用 JDK，运行阶段只保留 JRE + jar，显著减小镜像。
- **Compose**：多容器编排；`depends_on` 控制启动顺序，需配合 `healthcheck` 等依赖真正就绪。
- **数据卷**：`volume`/bind mount；数据库数据不要放容器层。
- **资源限制**：`--memory`；JVM 在容器内需用 `-XX:MaxRAMPercentage` 感知内存上限。
- **最佳实践**：`.dockerignore`、非 root 用户、`COPY` 在 `RUN` 依赖安装之后以利用缓存。

## 4. 底层原理

镜像层由内容寻址（digest）标识，构建时按指令顺序逐层检查缓存；某层变化后其后所有层重新构建。容器是镜像层之上加一层可写层，删除容器后该层丢失（除非用卷）。Compose 解析依赖图后按拓扑顺序启动，`depends_on` 只保证启动顺序不保证就绪（需 healthcheck/wait）。JVM 在容器内默认读取 cgroup 限制，需设置百分比否则可能按宿主机内存设置堆导致被 OOMKill。

## 5. 执行流程

`docker build`（分层、缓存）→ `docker run`（镜像 + 可写层）→ 进程运行 → `docker stop` → `docker rm`（可写层丢失）。Compose：`docker compose up -d` → 按依赖顺序启动 → healthcheck 就绪 → 应用可用。

## 6. 代码示例

[DockerDemo.java](../examples/DockerDemo.java)：镜像分层与缓存复用、COPY 源变化使后续层失效、多阶段构建只保留运行阶段、容器状态机、Compose 依赖拓扑排序与循环依赖检测、容器内存与 JVM 堆计算。

```powershell
java 08-engineering/examples/DockerDemo.java
```

期望 `PASS DockerDemo`。示例是规则模拟，不调用真实 `docker` 命令。

## 7. 实战练习

1. 写一个 Dockerfile（JDK 21 多阶段构建），比较单阶段与多阶段镜像大小；
2. 修改 `COPY` 的源文件，观察哪些层重新构建（缓存失效）；
3. 容器状态机：CREATED 时不能 `exec`，stop 后才能 `rm`；
4. Compose 定义 `app` 依赖 `db`/`mq`，断言启动顺序；加入循环依赖断言报错；
5. 容器 512MB，计算 `-XX:MaxRAMPercentage=75` 对应的堆。

## 8. 常见问题

- 把依赖安装写在 COPY 源码之后 → 每次改代码都重新安装依赖。
- 用 `latest` 标签，构建不可复现；应固定版本/镜像 digest。
- 数据库数据存在容器层，删容器丢数据。
- 容器内 JVM 堆按宿主机内存设置 → 被 OOMKill。
- 以 root 运行容器；缺少 `.dockerignore` 导致构建上下文过大。

## 9. 性能与风险

镜像层数过多增加拉取时间；多阶段构建可减少最终镜像。缓存失效会显著延长构建时间。容器内存限制小于 JVM 堆会 OOMKill（退出码 137）。容器日志要有滚动/限制，避免磁盘写满。

## 10. 面试问题

1. 镜像与容器的区别？答：只读分层 vs 镜像 + 可写层 + 进程。
2. 如何减小镜像体积？答：多阶段构建、alpine/slim 基础镜像、减少层数、`.dockerignore`。
3. Dockerfile 构建缓存如何工作？答：按指令顺序，某层变化后后续层失效。
4. 容器里 JVM 内存怎么配？答：`-XX:MaxRAMPercentage`。
5. Compose `depends_on` 保证就绪吗？答：不，需 healthcheck。

## 11. 验收标准

示例通过；独立练习能解释缓存失效、多阶段与 Compose 顺序；能给出可用 Dockerfile。

## 12. 参考资料

- [Docker 文档：Dockerfile 最佳实践](https://docs.docker.com/build/building/best-practices/)
- [Docker Compose 文档](https://docs.docker.com/compose/)