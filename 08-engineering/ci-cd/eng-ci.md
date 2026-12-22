---
title: 质量门禁与持续集成
id: eng-ci
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-git", "eng-junit"]
tags: ["CI/CD", "Pipeline", "Gate"]
estimated_hours: 4
---

# 质量门禁与持续集成

## 1. 学习目标

设计一条最小 CI 流水线（检出 → 构建 → 测试 → 打包）；理解 fail-fast 与条件执行（按变更类型跳过无关步骤）；能定义质量门禁（测试、结构、受保护文件）；知道分支保护与合并条件。

## 2. 前置知识

`eng-git`：[Git 基本工作流](../git/eng-git.md)；`eng-junit`：[测试用例与 JUnit 思维](../unit-testing/eng-junit.md)。

## 3. 核心概念

- **CI**：每次提交自动构建 + 测试 + 检查；**CD**：自动部署/发布。
- **流水线**：按顺序的步骤/阶段；失败即停止（fail fast）。
- **条件执行**：只改文档跳过编译/测试；只改代码跑全量。
- **质量门禁**：测试通过、lint 通过、未改受保护文件、覆盖率阈值等。
- **分支保护**：`main` 必须经 PR + 门禁通过才能合并；直接推送被拒。
- **产物**：构建产物（jar/镜像）可复现，固定依赖版本。
- **缓存**：依赖缓存（Maven/pip）加速构建。

## 4. 底层原理

CI 平台在代码推送/PR 时触发执行器；步骤在干净环境里运行，任一步骤非零退出即失败。GitHub Actions 用 workflow YAML 定义触发事件、job 与 step，矩阵可在多版本/多系统并行执行。检查通过后才能合并由仓库分支保护规则强制。CI 的价值在于"门禁自动化"，而非"跑一遍命令"。

## 5. 执行流程

push/PR → 触发流水线 → 检出 → 设置环境 → 条件判断（变更类型）→ 构建 → 测试 → 检查 → 打包/发布 → 报告结果 → 门禁决定是否可合并。

## 6. 代码示例

[CiCdDemo.java](../examples/CiCdDemo.java)：fail-fast（test 失败停止后续）、非阻塞步骤失败不阻断、按变更类型选择步骤（文档只有 markdown-check、代码跑 compile/test）、质量门禁三项判定、分支保护（main 需 PR + 门禁）、受保护文件拒绝、矩阵任务数。

```powershell
java 08-engineering/examples/CiCdDemo.java
```

期望 `PASS CiCdDemo`。

## 7. 实战练习

1. 流水线 `checkout → compile → test → package`，让 `test` 失败，断言后续步骤不执行；
2. 变更只含 `.md` 时断言不运行 `test`，只跑文档检查；
3. 门禁：测试/ lint /受保护文件三项，断言任一失败都不通过并列出原因；
4. `main` 分支直接推送不能合并，PR + 门禁通过才可以；
5. 配置一个矩阵（JDK 17/21 × ubuntu）说明任务数。

## 8. 常见问题

- 流水线只构建不跑测试（形同虚设）。
- 测试依赖本机环境/网络导致不稳定（flaky）。
- 没有缓存导致每次构建下载依赖很慢。
- `main` 不设分支保护，坏代码直接合入。
- 只测 happy path，门禁形同虚设；覆盖率阈值过低。

## 9. 性能与风险

构建时间过长会拖慢反馈；用缓存与并行/矩阵加速。构建环境污染要隔离（容器化 runner）。密钥用 CI secret 注入，不能打印到日志。产物要可追溯（版本号/commit）。

## 10. 面试问题

1. CI 与 CD 的区别？答：持续集成（构建测试）vs 持续交付/部署。
2. 什么是 fail-fast？答：失败立即停止后续步骤。
3. 如何只对改动跑相关步骤？答：按变更路径判断。
4. 质量门禁包含什么？答：测试、lint、覆盖率、受保护文件检查。
5. 分支保护怎么工作？答：PR 必须经门禁通过才能合并。

## 11. 验收标准

示例通过；独立练习能写出含门禁的流水线并解释条件执行；能指出至少三种反模式。

## 12. 参考资料

- [GitHub Actions 文档](https://docs.github.com/en/actions)
- [持续交付基金会：CI 实践](https://continuousdelivery.com/)