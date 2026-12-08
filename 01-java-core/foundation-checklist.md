# 第一阶段：Java 基础详细知识清单

本清单按能力链路覆盖 Java 与接口开发前置，不只罗列语法。主元数据在主题目录，个人状态在进度表。

目标：独立完成常规业务接口，解释执行过程，证明错误输入、资源关闭、权限与事务行为正确。

| ID | 主题 | 前置 ID | 学时预算 | 实战练习 | 验收要点 |
| --- | --- | --- | --- | --- | --- |
| `java-types` | 类型、数值与转换 | 无 | 2 | 实现金额边界和溢出检测 | 解释整型溢出、BigDecimal 构造与比较 |
| `java-control` | 控制流与方法 | java-types | 2 | 实现输入校验与批量计算 | 覆盖空输入、非法参数和终止条件 |
| `java-oop` | 封装、继承与多态 | java-control | 3 | 用接口隔离支付渠道 | 替换实现不修改业务编排 |
| `java-equality` | equals 与 hashCode 契约 | java-oop | 3 | 实现不可变业务键并用于 HashSet | 相等对象同哈希、冲突不误判 |
| `java-records` | 不可变对象与 record | java-equality | 2 | 设计不可变订单明细快照 | 解释浅不可变和可变 List 的风险 |
| `java-strings` | String 与字符串处理 | java-types | 2 | 实现日志脱敏与格式化 | 理解不可变、equals 与字符串拼接边界 |
| `java-list` | List 与安全遍历 | java-oop | 3 | 实现购物车过滤和批量删除 | 不发生遍历删除异常、说明随机访问代价 |
| `java-map` | Map、Set 与业务去重 | java-equality | 3 | 按订单号去重、检测冲突 | 覆盖重复键、null、哈希冲突 |
| `java-hashmap` | HashMap 寻址与扩容 | java-map | 4 | 追踪 put 与 resize 调用链 | 按 JDK 21 解释容量、阈值与线程不安全 |
| `java-ordering` | Comparator 与有序集合 | java-map | 2 | 金额加订单号稳定排序 | 比较器自反、传递、不用减法导致溢出 |
| `java-lru` | LinkedHashMap 与 LRU | java-map | 2 | 实现有限容量 LRU | 命中更新顺序、淘汰正确、不宣称线程安全 |
| `java-generics` | 泛型擦除与 PECS | java-oop | 3 | 实现类型安全 copy 方法 | 说明 extends 读、super 写与擦除限制 |
| `java-exceptions` | 异常设计与资源关闭 | java-control | 3 | 实现带 cause 的领域异常 | try-with-resources 关闭、异常链不丢失 |
| `java-io` | 文件 IO 与字符编码 | java-exceptions | 3 | 流式处理 UTF-8 CSV | 覆盖中文、空行、文件不存在与资源关闭 |
| `java-nio` | Path、Files 与 NIO 模型 | java-io | 3 | 比较阻塞 IO 与 Selector 流程 | 不把非阻塞等同异步、说明 buffer 状态 |
| `java-reflection` | 反射与动态调用 | java-oop | 3 | 基于白名单调用策略实现 | 覆盖方法不存在、InvocationTargetException |
| `java-annotations` | 注解与运行时解析 | java-reflection | 2 | 实现只读字段注解扫描 | 说明 Retention、Target、Inherited 范围 |
| `java-proxy` | JDK 动态代理 | java-reflection | 3 | 给接口调用增加耗时记录 | 解释接口代理、异常透传、Object 方法处理 |
| `java-spi` | ServiceLoader 与 SPI | java-oop | 2 | 加载两个插件实现 | 解释 providers 文件及加载失败 |
| `java-lambda` | 函数式接口与 Lambda | java-oop | 2 | 用 Predicate 组合业务过滤 | 说明捕获变量约束和副作用 |
| `java-stream` | Stream 聚合与收集 | java-lambda, java-map | 3 | 按用户汇总订单金额 | 重复键策略显式、结果不修改原始集合 |
| `java-optional` | Optional 的适用边界 | java-lambda | 1 | 返回可选查询结果 | 区分 orElse 与 orElseGet、不滥用字段 Optional |
| `eng-git` | Git 基本工作流 | 无 | 2 | 完成分支、差异检查与冲突处理 | 不强推、不提交密钥、能解释提交粒度 |
| `eng-maven` | Maven 生命周期与依赖 | eng-git | 3 | 解读 dependency:tree | 区分 scope、dependencyManagement、构建生命周期 |
| `eng-linux` | Linux 日志与进程诊断 | 无 | 3 | 在隔离环境定位端口与日志 | 说明命令含义和环境限制、不破坏主机 |
| `eng-http` | HTTP 与 REST API | 无 | 3 | 设计订单查询和错误响应 | 401/403、幂等方法、分页与协议边界 |
| `eng-junit` | 测试用例与 JUnit 思维 | java-exceptions | 3 | 为订单规则写参数化测试 | 覆盖正常、边界、失败，不只测 happy path |
| `db-sql` | SQL 与关系建模 | 无 | 4 | 设计用户订单表及查询 | 主外键、唯一约束、JOIN 和分页正确 |
| `db-jdbc` | JDBC 与本地事务 | db-sql, java-exceptions | 3 | 实现 preparedStatement 和事务回滚 | 无拼接注入、关闭资源、同连接提交回滚 |
| `eng-api` | 接口契约与输入校验 | eng-http, java-exceptions | 2 | 定义创建订单 DTO 和错误码 | 不信任客户端金额、明确重复请求行为 |
| `spring-intro` | 依赖注入与模块边界 | java-oop, java-annotations | 3 | 用构造器组装订单服务 | 依赖可替换、业务类不直接处理 HTTP |
| `boot-intro` | Spring Boot 最小业务闭环 | spring-intro, db-jdbc, eng-api | 4 | 将内存订单规则接到 HTTP 与持久层 | 接口可测、异常统一、未引入依赖前不伪称可运行 |
| `eng-security` | 认证、权限与敏感信息 | eng-http, boot-intro | 3 | 设计用户自己的订单访问规则 | 鉴权在服务端、越权被拒、日志无明文密码 |
| `eng-debug` | 调试与问题复盘 | java-exceptions, eng-junit | 2 | 复现一项 Bug 并写根因证据 | 修复前失败、修复后通过、保留边界说明 |

## 顺序与交付

语言链：类型 → 控制流 → OOP → 键契约 → 集合 → 泛型/异常 → IO/反射/注解/Stream。
接口链：Git/Maven/HTTP/SQL → JDBC/测试 → 最小 Spring Boot → 权限 → 项目一基础切片。
基础阶段不要求读完 HashMap 源码或掌握所有 JVM；源码深挖放阶段二，先保证使用正确。

Gate：独立实现用户自己的订单查询；参数错误明确返回、资源关闭、唯一约束防重、失败不产生半成品；能解释关键代码并提供测试证据。

学时为规划预算，不是实测；可缩小 UI/统计范围，不能省异常测试。
