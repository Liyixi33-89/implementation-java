# 工程能力 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [HttpDemo](HttpDemo.java) | eng-http | 401/403/404/400、幂等 POST/PUT/DELETE、分页边界 |
| [ApiDemo](ApiDemo.java) | eng-api | 服务端金额、校验错误码、请求指纹、回放与 409 冲突 |
| [JUnitDemo](JUnitDemo.java) | eng-junit | 参数化表、边界、异常、失败隔离 |
| [DebugDemo](DebugDemo.java) | eng-debug | 复现、修复前后断言、边界回归、证据 |
| [GitDemo](GitDemo.java) | eng-git | 分支提交、拒绝密钥、冲突、原子提交、status 解析 |
| [MavenDemo](MavenDemo.java) | eng-maven | 生命周期、scope、最近优先仲裁、dependencyManagement |
| [LinuxDemo](LinuxDemo.java) | eng-linux | 日志 Top N、端口检测、目录统计、grep 计数 |

需要 JDK 21。单个运行 `java 08-engineering/examples/HttpDemo.java`，全部运行 `python -B scripts/run_examples.py`。

示例通过只说明代码行为，不等于学习者掌握；必须另做独立练习与原理追问，才能更新 [学习进度](../../00-overview/learning-progress.md)。