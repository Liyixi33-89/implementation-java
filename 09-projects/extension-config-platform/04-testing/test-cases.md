# 测试用例任务

当前已交付并通过的本地零依赖测试（由 `python -B scripts/run_examples.py` 统一编译执行）：

| 类别 | 覆盖场景 | 所在测试入口 |
| --- | --- | --- |
| 类型校验 | `INT`/`BOOL`/`JSON` 合法性校验；创建与发布时非法值均返回 400 且不改版本 | [ConfigModels.java](../code/cfg/ConfigModels.java) / [ConfigHttpServer.java](../code/cfg/ConfigHttpServer.java) |
| 创建与重复 | 创建 201（v0）；重复创建同 key 返回 409 `CONFIG_EXISTS`；缺 key 返回 400 | [ConfigHttpServer.java](../code/cfg/ConfigHttpServer.java) |
| 乐观锁发布 | `expectedVersion` 匹配时版本 +1；旧版本发布返回 409 `VERSION_CONFLICT`（含 expected/actual） | [ConfigStoreTest.java](../code/cfg/ConfigStoreTest.java) / [ConfigHttpServer.java](../code/cfg/ConfigHttpServer.java) |
| 回滚 | 回滚以“发布新版本”落地（v0 → v3、v1 → v4），历史只增不删；目标版本不存在报错 | [ConfigStoreTest.java](../code/cfg/ConfigStoreTest.java) |
| 审计 | `CREATE`/`PUBLISH`/`ROLLBACK` 均记录；校验失败与版本冲突不记审计；`GET /configs/{key}/audits` 可查 | [ConfigStoreTest.java](../code/cfg/ConfigStoreTest.java) |
| 客户端缓存与订阅 | 版本未变刷新不触发回调；版本变更只回调一次；未知 key 抛 `ConfigNotFoundException` 且保留旧缓存 | [ConfigClient.java](../code/cfg/ConfigClient.java) |
| 持久化重放 | WAL 重开后当前版本、当前值、历史版本一致；**审计也恢复**（CREATE/PUBLISH/ROLLBACK） | [ConfigStoreTest.java](../code/cfg/ConfigStoreTest.java) |
| 一致性边界（CFG-001/008/012/013） | WAL 写失败 → 内存与审计不变；含制表符/换行/中文的值重放原样；残缺尾记录启动不失败并截断 | [ConfigSafetyRegressionTest.java](../code/cfg/ConfigSafetyRegressionTest.java) |
| 封装与校验（CFG-003/009） | 严格 JSON 拒绝 `{invalid}`/尾逗号/未闭合；`get()` 快照隔离 | [ConfigSafetyRegressionTest.java](../code/cfg/ConfigSafetyRegressionTest.java) |
| HTTP 安全（CFG-004/005） | 无令牌 401；超大请求体 413；审计 operator 取认证头而非请求体 | [ConfigHttpServer.java](../code/cfg/ConfigHttpServer.java) |
| 客户端并发（CFG-006/007） | 8 线程并发 refresh 只回调 1 次、缓存无丢更新、`lastSyncVersion(key)` 按 key 推进 | [ConfigSafetyRegressionTest.java](../code/cfg/ConfigSafetyRegressionTest.java) |
| WAL fail-stop（CFG-014） | WAL 失败后 `walBroken()` 为 true、后续写入拒绝、内存不变 | [ConfigSafetyRegressionTest.java](../code/cfg/ConfigSafetyRegressionTest.java) |
| 快照与严格 JSON | `create()` 返回值也是快照（改它不影响存储）；RFC 8259 空白/数字（拒 NBSP/阿拉伯数字）；`\u` 转义仅 ASCII 十六进制 | [ConfigSafetyRegressionTest.java](../code/cfg/ConfigSafetyRegressionTest.java) / [ConfigModels.java](../code/cfg/ConfigModels.java) |
| 订阅隔离 | 一个 listener 抛异常不影响其他 listener；`listenerFailures()` 计数 | [ConfigSafetyRegressionTest.java](../code/cfg/ConfigSafetyRegressionTest.java) |
| HTTP 严格 JSON | 畸形 JSON → 400 `INVALID_JSON`；转义引号/反斜杠值正确还原；operator 可被伪造（已知边界） | [ConfigHttpServer.java](../code/cfg/ConfigHttpServer.java) |

**尚未覆盖**：真实 MySQL 存储、注册中心/长连接推送订阅、客户端跨进程部署（planned）。
