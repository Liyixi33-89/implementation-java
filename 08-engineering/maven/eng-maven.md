---
title: Maven 生命周期与依赖
id: eng-maven
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-git"]
tags: ["Maven", "Dependency", "Lifecycle"]
estimated_hours: 3
---

# Maven 生命周期与依赖

## 1. 学习目标

说清 Maven 生命周期各阶段；区分 `scope`（compile/test/provided/runtime）对 classpath 的影响；用 `dependency:tree` 解读依赖冲突与版本仲裁；知道 `dependencyManagement` 的作用。

## 2. 前置知识

`eng-git`：[Git 基本工作流](../git/eng-git.md)。

## 3. 核心概念

- **生命周期**：`validate → compile → test → package → verify → install → deploy`；执行后一阶段会先执行前面所有阶段。
- **scope**：`compile`（默认，参与编译与运行）、`test`（仅测试）、`provided`（编译需要、运行由环境提供）、`runtime`（运行需要）。
- **传递依赖**：A 依赖 B、B 依赖 C，则 A 可能拿到 C。
- **仲裁规则**：最近优先（路径最短）；同深度先声明者优先；`dependencyManagement` 可显式覆盖版本。
- **`dependency:tree`**：查看依赖树与冲突。

## 4. 底层原理

Maven 用 POM 描述构建；依赖解析按坐标 `groupId:artifactId:version` 从本地/远程仓库下载。scope 决定依赖是否进入编译 classpath、测试 classpath、运行 classpath。版本冲突按"最近优先"仲裁，而不是简单取最高版本——这常导致"明明升级了依赖却用了旧版"。`dependencyManagement` 不引入依赖，只统一管理版本。

## 5. 执行流程

解析 POM → 下载依赖 → 按阶段执行插件（compile → surefire test → jar → install）→ 输出到 `target/`。依赖树用于排查冲突。

## 6. 代码示例

[MavenDemo.java](../examples/MavenDemo.java)：生命周期阶段序列、test/provided 不进入运行 classpath、传递依赖、最近优先仲裁、`dependencyManagement` 覆盖版本。

```powershell
java 08-engineering/examples/MavenDemo.java
```

期望 `PASS MavenDemo`。示例是规则模拟，不调用真实 Maven。

## 7. 实战练习

1. 用 `mvn dependency:tree` 打印一个工程（或本仓库无依赖的替代分析）的依赖树；
2. 构造一个"直接依赖 2.0 vs 传递依赖 1.0"的冲突，说明仲裁结果；
3. 用 `dependencyManagement` 把传递版本统一到 2.0；
4. 说明 `test` 与 `provided` 的区别；
5. 说明为什么 `mvn verify` 会执行 `test`。

## 8. 常见问题

- 以为 `mvn package` 不跑测试——默认会跑 `test` 阶段。
- 用 `dependencyManagement` 但子模块没声明依赖，版本不生效。
- 依赖冲突按"最高版本"猜测——实际是最近优先。
- 加了 `optional` 或 `provided` 却期望运行时有类。
- 多模块工程子模块未 `install` 导致依赖解析失败（需 `-am`）。

## 9. 性能与风险

依赖越多构建越慢、冲突面越大；引入新依赖前先看是否已有同功能。构建仓库要加镜像/缓存；CI 上使用固定版本避免漂移。安全：定期扫描已知漏洞；不要把密码写进 `settings.xml` 提交到仓库。

## 10. 面试问题

1. Maven 生命周期有哪些阶段？答：validate..deploy。
2. scope 有哪几种？区别？答：compile/test/provided/runtime。
3. 依赖冲突如何仲裁？答：最近优先、同深度先声明、dependencyManagement。
4. `dependencyManagement` 与 `dependencies` 的区别？答：管理版本 vs 声明依赖。
5. 如何排查依赖冲突？答：`dependency:tree`、`-Dverbose`。

## 11. 验收标准

示例通过；独立练习能解释 scope、生命周期与仲裁结果；能读懂依赖树。

## 12. 参考资料

- [Maven 官方文档](https://maven.apache.org/guides/)
- [Maven 依赖机制](https://maven.apache.org/guides/introduction/introduction-to-dependency-mechanism.html)