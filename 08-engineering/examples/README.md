# 工程能力 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [HttpDemo](HttpDemo.java) | eng-http | 401/403/404/400、幂等 POST/PUT/DELETE、分页边界 |
| [TcpLifecycleDemo](TcpLifecycleDemo.java) | eng-network-tcp | 回环 Socket 分帧、读超时后继续使用、半关闭与 EOF |
| [ApiDemo](ApiDemo.java) | eng-api | 服务端金额、校验错误码、请求指纹、回放与 409 冲突 |
| [JUnitDemo](JUnitDemo.java) | eng-junit | 参数化表、边界、异常、失败隔离 |
| [DebugDemo](DebugDemo.java) | eng-debug | 复现、修复前后断言、边界回归、证据 |
| [GitDemo](GitDemo.java) | eng-git | 分支提交、拒绝密钥、冲突、原子提交、status 解析 |
| [MavenDemo](MavenDemo.java) | eng-maven | 生命周期、scope、最近优先仲裁、dependencyManagement |
| [LinuxDemo](LinuxDemo.java) | eng-linux | 日志 Top N、端口检测、目录统计、grep 计数 |
| [DockerDemo](DockerDemo.java) | eng-docker | 镜像分层与缓存、多阶段、容器状态、Compose 顺序、内存 |
| [CiCdDemo](CiCdDemo.java) | eng-ci | fail-fast 流水线、条件步骤、门禁、分支保护、矩阵 |
| [IntegrationTestDemo](IntegrationTestDemo.java) | eng-it | 容器生命周期、测试隔离、回滚、失败记录、迁移幂等 |
| [ObservabilityDemo](ObservabilityDemo.java) | eng-observe | TraceId span 树、日志串联、P95/P99、错误率、告警 |
| [SolidDemo](SolidDemo.java) | eng-solid | SRP 拆分、DIP 注入、LSP 正方形陷阱、OCP 策略、ISP 拆接口 |
| [CleanCodeDemo](CleanCodeDemo.java) | eng-clean | 命名、守卫子句、异常边界、枚举、短函数、防御性拷贝 |
| [PatternsDemo](PatternsDemo.java) | eng-patterns | 策略、工厂、状态机合法/非法迁移、事件总线 |
| [DddDemo](DddDemo.java) | eng-ddd | 值对象、聚合不变量、状态迁移、用例编排、领域事件 |
| [AuthzJwtDemo](AuthzJwtDemo.java) | eng-auth-jwt | JWT 验签/过期/篡改/吊销、RBAC 权限与资源归属、会话 vs JWT |
| [JsonLogDemo](JsonLogDemo.java) | eng-serialization-log | 长整型转字符串、ISO 时间、脱敏、异步日志丢弃、反序列化白名单 |

需要 JDK 21。单个运行 `java 08-engineering/examples/HttpDemo.java`，全部运行 `python -B scripts/run_examples.py`。

示例通过只说明代码行为，不等于学习者掌握；必须另做独立练习与原理追问，才能更新 [学习进度](../../00-overview/learning-progress.md)。