# Spring 专题追问（5 题）

[返回 Spring 索引](README.md)

先口述原理与故障判断，再对照源码断言。使用 JDK 21，在仓库根目录执行 `java 05-framework/examples/SpringBeanDemo.java` 可单独运行示例，其他题替换为相应的示例路径。运行通过只打印 `PASS` 摘要；下文的事件、计数和响应是源码中的断言或练习预期，不是终端输出，也不是真实 Spring 容器或数据库的验证结果。补充练习未提供实现。

## 1. Bean 在什么时候拿到依赖，初始化和销毁回调由谁执行？

正文：[Bean 生命周期与扩展点](../../05-framework/spring/spring-bean.md)。

- **原理追问**：以常规单例创建为例：构造器注入随实例化完成，字段注入在实例化之后；`BeanPostProcessor` 处理 Bean 实例，`@PostConstruct` 由初始化前的后处理器触发，先于 `afterPropertiesSet`，初始化后处理可包装返回对象。`BeanFactoryPostProcessor` 改的是定义，不是已创建的实例。正常关闭容器时，受管单例的销毁回调负责释放资源；启用相应注解处理时，Spring 会先调用 `@PreDestroy` 方法，再调用 `DisposableBean.destroy()`。
- **故障场景**：订单服务在构造器里读取字段注入的缓存，启动即报空指针。先确认依赖是何时注入的；必需依赖改用构造器传入，需等注入完成的初始化放到初始化回调，不用延迟加载掩盖依赖问题。
- **动手验证**：对照 [SpringBeanDemo](../../05-framework/examples/SpringBeanDemo.java) 的事件列表，检查实例化 → `beforeInit` → `postConstruct` → `afterPropertiesSet`，并断言两次获取是同一实例、构造器注入拿到同一个依赖，关闭后两个销毁回调均被触发。迷你容器先调 `destroy()` 再调其 `@PreDestroy`，不能用它证明 Spring 中这两个回调的顺序，也未验证真实容器的属性填充或代理创建。

## 2. 为什么从外部调用有通知，而 `this` 调用没有？

正文：[代理边界与切面](../../05-framework/spring-aop/spring-aop.md)。

- **原理追问**：在代理模式下，调用经代理才会进拦截器链；JDK 动态代理拦截接口方法，类代理依靠子类覆写目标方法，不能覆写 `final` 或 `private` 方法。`this` 上的调用不经过代理；外层已有事务时，内层代码仍可在该事务中执行，但内层声明的传播策略不会被单独应用。
- **故障场景**：批量下单方法直接调用同一个 Bean 中声明了 `REQUIRES_NEW` 的审核写入，订单回滚后审核记录也没了。先确认是否走代理；若业务确实需要审核独立提交，把审核写入移到另一个 Bean，经注入的代理调用，并验证两个提交边界。
- **动手验证**：对照 [SpringAopDemo](../../05-framework/examples/SpringAopDemo.java)，正常代理调用记录 `before:findOrder`、`afterReturning:findOrder`；失败记录 `afterThrowing:findOrder` 并透传 `IllegalStateException`。`proxy.selfCall()` 的外层 `before:selfCall` 只有一次。内部调用的是私有方法；测试在通知记录中查找的 `self-internal` 是目标方法体的标记，不是记录通知时用的方法名，因此这不能证实同一可代理方法在内外调用时的差异。补充练习（未提供实现）：让同一个公开接口方法分别由外部代理和目标对象内部的 `this` 调用，断言方法体执行两次，但该方法的 `Before` 只记录一次。示例未验证 Spring 的类代理或真实事务切面。

## 3. 内层失败、外层捕获异常后，哪些写入会留下？

正文：[事务传播与失效排查](../../05-framework/spring-transaction/spring-transaction.md)。

- **原理追问**：调用经代理时，`REQUIRED` 加入已有事务，没有事务才新建；`REQUIRES_NEW` 挂起已有事务并开启独立事务，内层一旦提交就不受外层回滚影响。已有外层事务且事务管理器支持保存点时，`NESTED` 可只回滚内层修改，但内层成功也不独立提交。默认对冒出代理边界的 `RuntimeException`/`Error` 回滚；受检异常可用 `rollbackFor` 纳入。异常若在拦截器看到前被吞掉，不能靠该异常触发回滚；已有的 rollback-only 标记也不会因外层 `catch` 而消失。
- **故障场景**：创建订单时，另一个 Bean 用 `REQUIRED` 写明细，抛出运行时异常并将共享事务标为 rollback-only。外层业务方法捕获后正常返回，但事务代理在提交时向调用方抛出 `UnexpectedRollbackException`。先核对代理边界、事务管理器和异常传播，再判断明细是否真的需要独立提交，不用 `REQUIRES_NEW` 盲改。
- **动手验证**：对照 [SpringTransactionDemo](../../05-framework/examples/SpringTransactionDemo.java)：`REQUIRED` 的外层失败用例有回滚日志、无提交日志；`REQUIRES_NEW` 有 `commit:tx2` 与 `rollback:tx1`；`NESTED` 有 `savepoint:rollback-inner` 与外层提交日志。`currentTx` 未设置，`innerRequired()` 实际另取事务编号；回滚不会撤销内存表写入，受检异常的回滚规则也只列在清单中。补充练习（未提供实现）：用内存暂存写入模拟提交与保存点，断言外层失败时 `REQUIRED` 无记录、`REQUIRES_NEW` 仅保留内层；内层回滚到保存点且外层提交时只保留外层。再比较受检异常在默认规则与 `rollbackFor` 下分别提交、回滚；这不是 JDBC 验证。

## 4. 参数错误在哪一层拦截，为什么不能和业务失败一起返回 500？

正文：[MVC 请求处理链](../../05-framework/spring-mvc/spring-mvc.md) · [参数与业务校验](../../05-framework/validation/spring-validation.md)。

- **原理追问**：Servlet `Filter` 在 MVC 分发链外；`DispatcherServlet` 匹配 handler 后运行拦截器，再由 `HandlerAdapter` 完成参数绑定、校验和方法调用。`preHandle` 返回 `false` 会短路，只有此前 `preHandle` 返回 `true` 的拦截器会收到 `afterCompletion`。请求体约束（含 `@Valid` 嵌套与 `@Validated` 分组）失败可映射为 400 和字段错误；库存、限购等由业务层判定，依赖并发状态的判断与写入需要条件更新或事务内加锁，不能只靠预读。MVC 的异常处理不直接覆盖 Filter 链中的异常。
- **故障场景**：创建订单缺 `address.city` 却进入写单逻辑，库存不足又被报成 500。检查嵌套校验和创建分组；若 `address` 对象本身也必填，还要加非空约束，级联校验不会拒绝 `null`。字段错误应带 `field`、`code`、`message` 且不进入业务；合法请求的库存不足返回约定业务码，未知异常才走通用 500 且不泄露堆栈。
- **动手验证**：在 [SpringMvcDemo](../../05-framework/examples/SpringMvcDemo.java) 核对正常请求的 `pre:/orders` → `post:200` → `after:ok`。示例只有一个拦截器，拒绝时返回 403，只记录 `pre:/orders`，未验证多个拦截器的短路回调；`page=abc` 的 400 是 handler 返回的，不是框架参数绑定。[ValidationDemo](../../05-framework/examples/ValidationDemo.java) 对同时出错的输入收集 6 个错误（含 `address.city`、`address.zip`），数量为 11 的更新报 `quantity` 错误，且能区分 `LIMIT` 与 `OUT_OF_STOCK`。两例没有集成：补充练习（未提供实现）可用业务调用计数，断言字段不合法时返回 400 且调用次数为 0。

## 5. 引入 Starter 后，为什么默认 Bean 仍可能不出现？

正文：[Boot 自动配置与 Starter](../../05-framework/spring-boot/boot-config.md)。

- **原理追问**：以 Boot 3 的自动配置为例，`@EnableAutoConfiguration` 从 `AutoConfiguration.imports` 导入候选配置，是否注册还要看类路径、实际属性值和匹配的 Bean 是否已注册。`@ConditionalOnMissingBean` 让默认配置在已有匹配 Bean 时退让，而不是无条件覆盖；判断时要核对匹配类型或名称与评估时机。
- **故障场景**：一个以 `app.cache.enabled` 控制默认缓存的自定义 Starter 在开发环境生成 Bean，另一个环境没有。先核对生效 Profile 和属性值，再看条件评估报告，区分配置未导入、依赖类缺失、属性不匹配或用户自定义 Bean 使默认配置退让。
- **动手验证**：对照 [BootConfigDemo](../../05-framework/examples/BootConfigDemo.java)，`app.cache.enabled=true` 且未登记 `cacheManager` 时匹配，登记同名 Bean 后不匹配；把 `app.mq.type` 改为 `rabbitmq` 后，RocketMQ 配置不匹配；不存在的类也不匹配。示例用布尔值和 `Map` 模拟候选导入与 Profile 覆盖，`demo.client.timeout-ms=3000` 也只是拼进字符串。它未验证真实资源加载、按类型匹配、属性绑定或客户端超时。
