# 代码入口

[ConfigVersionDemo.java](ConfigVersionDemo.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。

`java 09-projects/extension-config-platform/code/ConfigVersionDemo.java`

## 配置中心工程切片（JDK 21，零第三方依赖）

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 模型 | [ConfigModels.java](cfg/ConfigModels.java) | `ConfigType`（STRING/INT/BOOL/JSON）与类型校验、`ConfigVersion`、`ConfigEntry`（含 `history` 与 `initialValue`）、审计条目、版本冲突/校验异常 |
| 存储 | [ConfigStore.java](cfg/ConfigStore.java) | 创建/发布（乐观锁 `expectedVersion`，冲突抛 `VersionConflictException`）、回滚（发布新版本，历史只增不删）、审计、WAL 重放 |
| 客户端 | [ConfigClient.java](cfg/ConfigClient.java) | 本地缓存 + 版本增量刷新、订阅回调、获取失败保留旧缓存 |
| HTTP 端点 | [ConfigHttpServer.java](cfg/ConfigHttpServer.java) | JDK `HttpServer` + 有界线程池：`POST /configs`、`GET/PUT /configs/{key}`、`POST /configs/{key}/rollback`、`GET /configs/{key}/audits`；内建端到端用例 |
| 专项验收 | [ConfigStoreTest.java](cfg/ConfigStoreTest.java) | 版本单调递增、CAS 冲突、类型校验、回滚生成新版本且保留历史、审计、WAL 重放 |

## 当前边界

单进程（存储层内部锁）+ WAL 持久化替身；**未接入真实 MySQL、注册中心/长连接推送、客户端跨进程部署与多实例分布式订阅**。
