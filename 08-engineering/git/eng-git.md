---
title: Git 基本工作流
id: eng-git
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: []
tags: ["Git", "Workflow"]
estimated_hours: 2
---

# Git 基本工作流

## 1. 学习目标

完成分支创建、差异检查、冲突解决与合并；能说明提交粒度与提交信息规范；知道哪些文件不能提交（密钥、构建产物）；会安全地撤销本地改动而不是强推。

## 2. 前置知识

无前置主题 ID。需要会用命令行。

## 3. 核心概念

- **三区**：工作区 → 暂存区 → 仓库（commit）。
- **分支**：`git switch -c feature/x`，合并用 `merge` 或 `rebase`。
- **差异检查**：`git status --short`、`git diff`、`git diff --staged`。
- **冲突**：同一路径同一区域被两侧修改；解决后 `git add` 并完成合并。
- **提交粒度**：一个提交一件事；提交信息写"改了什么 + 怎么验证"。
- **禁止**：强推共享分支、提交 `.env`/密钥/构建产物。

## 4. 底层原理

提交是文件树快照 + 父提交指针；分支只是指向提交的指针。`merge` 生成合并提交保留分叉历史；`rebase` 把提交重放到新基底，改写提交哈希。冲突是 Git 无法自动决定同一区域的取舍，必须人工解决。`.gitignore` 阻止未跟踪文件被误提交；`.gitattributes` 统一换行避免 CRLF 污染。

## 5. 执行流程

`status` / `diff` 确认改动 → 暂存 → `commit` → 切分支 → 合并/解决冲突 → 验证（测试）→ 推送。发现提交了敏感文件：从暂存移除并重写历史（谨慎），不能只删文件。

## 6. 代码示例

[GitDemo.java](../examples/GitDemo.java)：分支暂存与提交、拒绝 `.env`/含 secret 路径、同路径冲突检测与未解决禁止提交、混合提交非原子判定、`git status --porcelain` 解析、`.gitattributes` 换行统一。

```powershell
java 08-engineering/examples/GitDemo.java
```

期望 `PASS GitDemo`。示例是规则模拟，不调用真实 `git` 命令。

## 7. 实战练习

在本地仓库完成：
1. 创建分支并提交一次业务代码；
2. 用 `git status --porcelain` 与 `git diff` 检查改动；
3. 制造一次冲突并解决（记录冲突文件与解决方式）；
4. 把代码 + 文档拆成两个独立提交（说明为什么更原子）；
5. 配置 `.gitignore` 排除 `.env`、`target/`；试提交 `.env` 确认被拒。

## 8. 常见问题

- `git add .` 把 `.env`/构建产物一起提交。
- 用 `git push --force` 覆盖共享分支历史。
- 大提交混入无关格式化改动，review 困难。
- 冲突解决后忘记 `git add` 或忘记跑测试。
- 修改已推送的提交需要 `rebase -i` + 强推，应只在私有分支做。

## 9. 性能与风险

仓库体积：不要把二进制大文件、heap dump 提交进 Git；用 LFS 或外部存储。历史改写有风险，团队共享分支禁止。提交信息与 PR 描述应能追溯"为什么改"。回退用 `git revert` 生成反向提交，比 reset 更安全。

## 10. 面试问题

1. `merge` 与 `rebase` 的区别？答：保留分叉 vs 线性重放、改写哈希。
2. 如何撤销已提交但未推送的改动？答：`reset --soft/--mixed` 或 `revert`（已推送）。
3. 冲突是什么、怎么解？答：同一区域两侧修改，人工取合并结果。
4. `.gitignore` 与 `.gitattributes` 的区别？答：忽略文件 vs 属性（换行/二进制）。
5. 密钥误提交怎么办？答：立即轮换密钥、清理历史、确认未泄露。

## 11. 验收标准

示例通过；独立练习有分支、冲突、原子提交与 `.gitignore` 验证；能解释提交粒度。

## 12. 参考资料

- [Git 官方文档](https://git-scm.com/docs)
- [Pro Git](https://git-scm.com/book/zh/v2)