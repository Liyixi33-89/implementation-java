# 配置客户端：本地缓存、版本增量与订阅

已交付：`cfg.ConfigClient`（缓存 + 订阅 + 拉取失败保留旧缓存）。

## 交付内容

- **本地缓存**：`CachedValue(value, version)`；`refresh(key)` 拉最新版本，仅版本变化时更新缓存并触发订阅回调。
- **订阅**：`subscribe(key, listener)`；同版本重复刷新不重复回调。
- **stale fallback**：拉取失败（如未知 key 抛 `ConfigNotFoundException`）时保留旧缓存可读，不让业务无配置可用。
- **并发保护**（审查修复 CFG-006）：缓存/订阅/追踪列表改用 `ConcurrentHashMap` / `CopyOnWriteArrayList`，`refresh` 串行化——8 线程并发刷新只回调 1 次、不丢更新。
- **同步进度**：按 key 记录 `lastSyncVersion(key)`（不同 key 的版本号各自独立，不能混成全局游标）；`lastSyncVersions()` 返回快照。
- **订阅回调隔离**：单个 listener 抛异常被捕获并计入 `listenerFailures()`，不影响其他订阅者（缓存已更新，后续 refresh 不会再触发它）。

## Gate（已通过）

- 首次拉取、版本未变不回调、变更只回调一次、回滚产生新版本、失败后旧缓存保留。
- 证据：`ConfigClient` 自检、`ConfigSafetyRegressionTest` 并发用例。

## 下一步

`phase-04-api.md`：HTTP 管理端点与安全边界；真实 MySQL/推送订阅仍 planned。
