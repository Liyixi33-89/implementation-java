# 一致性边界与故障恢复

本阶段记录配置治理项目审查后的稳定性修复（CFG-001～013）与仍未完成项。

## 已修复

| 编号 | 问题 | 修复 |
| --- | --- | --- |
| CFG-001 | WAL 失败时内存已被修改 | `appendWal` 先执行成功才改内存/审计；WAL 失败内存不变 |
| CFG-002 | 重放不恢复审计 | `replayLine` 重建 `AuditEntry`（CREATE/PUBLISH/ROLLBACK） |
| CFG-003 | JSON 校验只看首尾 | 严格递归下降 JSON 语法校验（`{invalid}` 被拒） |
| CFG-004 | HTTP 无认证/操作者可伪造 | `X-Admin-Token` 鉴权；`X-Operator` 可信来源（请求体仅 `claimed` 兜底） |
| CFG-005 | 请求体无上限 | 64 KiB 上限，超限 413 |
| CFG-006 | 客户端集合非线程安全 | `ConcurrentHashMap`/`CopyOnWriteArrayList` + 刷新串行化 |
| CFG-007 | `lastSyncVersion` 不更新 | 拉取到更高版本时单调推进 |
| CFG-008 | WAL 字段被制表符/换行破坏 | 字段 base64 编码，重放解码 |
| CFG-009 | `get()` 暴露可变内部对象 | 返回 `snapshot()` 防御性拷贝 |
| CFG-012 | 单次 `write` 可能没写完 | 循环写完整 `ByteBuffer`，写 0 抛错 |
| CFG-013 | 残缺尾记录导致启动失败 | 启动时截断最后半行并继续 |
| CFG-011 | 实施阶段文档是通用模板 | 已按真实配置中心重写 phase-01～05 |

## Gate（已通过）

- `ConfigSafetyRegressionTest` 覆盖：WAL 失败回滚、审计重放、特殊字符还原、残缺尾记录、快照隔离、严格 JSON、8 线程并发客户端。
- `ConfigHttpServer` 覆盖：401、413、operator 来源。

## 仍未完成（planned）

- 真实 MySQL 存储与并发 CAS 校验。
- 长连接/推送订阅（当前客户端按版本拉取）。
- 多实例分布式订阅。
