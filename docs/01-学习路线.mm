<?xml version="1.0" encoding="UTF-8"?>
<map version="1.0.1">
  <node TEXT="初级→中级 Java 后端 · 24 周">
    <font BOLD="true" SIZE="14"/>
    <node TEXT="三个转变" POSITION="right">
      <node TEXT="会用技术 → 理解原理"/>
      <node TEXT="写业务接口 → 独立负责业务模块"/>
      <node TEXT="修简单 Bug → 分析定位解决线上问题"/>
    </node>
    <node TEXT="阶段一 Java 核心进阶 (W1-W4)" POSITION="right">
      <node TEXT="集合框架">
        <node TEXT="ArrayList 扩容/底层数组/删除元素"/>
        <node TEXT="LinkedList 双向链表/适用场景"/>
        <node TEXT="HashMap 哈希算法/数组+链表+红黑树/扩容"/>
        <node TEXT="ConcurrentHashMap CAS + synchronized"/>
        <node TEXT="HashSet 去重与 HashMap 关系"/>
        <node TEXT="TreeMap 红黑树/排序规则"/>
        <node TEXT="LinkedHashMap 插入顺序/LRU 思想"/>
      </node>
      <node TEXT="高级特性">
        <node TEXT="泛型 类型擦除/上下界"/>
        <node TEXT="反射 Class/Method/Field/动态调用"/>
        <node TEXT="注解 自定义/元注解/运行时解析"/>
        <node TEXT="动态代理 JDK 与 CGLIB"/>
        <node TEXT="SPI ServiceLoader"/>
        <node TEXT="Lambda 函数式接口 + Stream API"/>
        <node TEXT="IO BIO/NIO/AIO/零拷贝"/>
        <node TEXT="异常体系/自定义异常"/>
      </node>
      <node TEXT="JVM">
        <node TEXT="内存结构 程序计数器/虚拟机栈/本地方法栈/堆/方法区(元空间)"/>
        <node TEXT="GC Roots 与可达性分析"/>
        <node TEXT="新生代/老年代 Minor-Major-Full GC"/>
        <node TEXT="G1 / ZGC 基本原理"/>
        <node TEXT="启动参数/堆配置/GC 日志分析"/>
        <node TEXT="OOM 与内存泄漏排查 (MAT)"/>
        <node TEXT="线程死锁排查 (jstack)"/>
      </node>
      <node TEXT="Gate 1">
        <node TEXT="讲透 HashMap put 全路径"/>
        <node TEXT="讲透一次 Young GC 与对象晋升"/>
        <node TEXT="给 heap dump 说出三步排查法"/>
      </node>
    </node>
    <node TEXT="阶段二 并发编程 (W5-W6)" POSITION="right">
      <node TEXT="多线程基础">
        <node TEXT="线程生命周期 / Thread / Runnable / Callable"/>
        <node TEXT="synchronized 锁升级"/>
        <node TEXT="volatile 可见性与禁止重排序"/>
        <node TEXT="wait / notify"/>
        <node TEXT="ThreadLocal 与内存泄漏"/>
        <node TEXT="死锁成因与排查"/>
      </node>
      <node TEXT="JUC">
        <node TEXT="ReentrantLock 公平/非公平/可重入"/>
        <node TEXT="AQS 同步队列/独占/共享"/>
        <node TEXT="CAS 与 ABA 问题"/>
        <node TEXT="原子类 Atomic"/>
        <node TEXT="CountDownLatch / CyclicBarrier"/>
        <node TEXT="Semaphore 信号量限流"/>
        <node TEXT="BlockingQueue"/>
        <node TEXT="CompletableFuture 异步编排"/>
      </node>
      <node TEXT="线程池 (重点)">
        <node TEXT="ThreadPoolExecutor 七大参数"/>
        <node TEXT="执行流程与拒绝策略"/>
        <node TEXT="参数如何配置"/>
        <node TEXT="避免资源耗尽"/>
        <node TEXT="自研线程池参数实验"/>
      </node>
      <node TEXT="JMM 进阶">
        <node TEXT="happens-before"/>
        <node TEXT="指令重排序"/>
        <node TEXT="可见性/有序性/原子性"/>
        <node TEXT="ForkJoinPool"/>
        <node TEXT="Java 21 虚拟线程 (IO 密集型)"/>
      </node>
      <node TEXT="Gate 2">
        <node TEXT="AQS 独占锁获取流程"/>
        <node TEXT="写出七大参数并说明满载行为"/>
        <node TEXT="ThreadLocal 泄漏成因"/>

      </node>
    </node>
    <node TEXT="阶段三 Spring 生态 (W7-W9)" POSITION="left">
      <node TEXT="Spring Framework">
        <node TEXT="IOC 控制反转与依赖注入"/>
        <node TEXT="Bean 生命周期与作用域"/>
        <node TEXT="AOP 动态代理/切面/通知"/>
        <node TEXT="声明式事务与传播机制"/>
        <node TEXT="循环依赖与三级缓存"/>
        <node TEXT="ApplicationEvent 事件机制"/>
        <node TEXT="BeanPostProcessor / FactoryBean"/>
      </node>
      <node TEXT="Spring Boot">
        <node TEXT="自动配置原理"/>
        <node TEXT="Starter 与条件装配"/>
        <node TEXT="配置文件加载与 Profile"/>
        <node TEXT="Actuator 监控"/>
        <node TEXT="自定义 Starter"/>
        <node TEXT="全局异常处理与参数校验"/>
        <node TEXT="日志配置"/>
      </node>
      <node TEXT="MyBatis">
        <node TEXT="执行流程"/>
        <node TEXT="Mapper 动态代理"/>
        <node TEXT="一级缓存/二级缓存"/>
        <node TEXT="动态 SQL"/>
        <node TEXT="插件机制"/>
        <node TEXT="N+1 查询问题"/>
        <node TEXT="批量插入优化"/>
      </node>
      <node TEXT="Spring 进阶">
        <node TEXT="Security / Validation"/>
        <node TEXT="Cache / Task"/>
        <node TEXT="Web MVC"/>
      </node>
      <node TEXT="Gate 3">
        <node TEXT="Bean 生命周期与 AOP 代理产生时机"/>
        <node TEXT="复现同类调用事务失效"/>
        <node TEXT="三级缓存为什么需要第三级"/>
      </node>
    </node>
    <node TEXT="阶段四 MySQL + Redis (W10-W12)" POSITION="left">
      <node TEXT="MySQL 索引">
        <node TEXT="InnoDB 存储引擎"/>
        <node TEXT="B+Tree 索引"/>
        <node TEXT="聚簇索引 / 二级索引"/>
        <node TEXT="联合索引 + 最左前缀"/>
        <node TEXT="覆盖索引 / 回表"/>
        <node TEXT="索引失效场景"/>
      </node>
      <node TEXT="MySQL 事务与锁">
        <node TEXT="ACID"/>
        <node TEXT="MVCC / Read View"/>
        <node TEXT="Undo Log / Redo Log / Binlog"/>
        <node TEXT="行锁 / 表锁"/>
        <node TEXT="间隙锁 / Next-Key Lock"/>
        <node TEXT="死锁分析"/>
      </node>
      <node TEXT="SQL 优化">
        <node TEXT="EXPLAIN 执行计划"/>
        <node TEXT="慢 SQL 分析"/>
        <node TEXT="分页优化 / 深分页"/>
        <node TEXT="大数据量批量操作"/>
      </node>
      <node TEXT="Redis 数据结构">
        <node TEXT="String 缓存/计数器"/>
        <node TEXT="Hash 对象存储"/>
        <node TEXT="List 队列"/>
        <node TEXT="Set 去重/交集"/>
        <node TEXT="ZSet 排行榜"/>
        <node TEXT="Bitmap 签到"/>
        <node TEXT="HyperLogLog UV"/>
        <node TEXT="GEO 地理位置"/>
      </node>
      <node TEXT="Redis 机制">
        <node TEXT="单线程模型与多线程 I/O"/>
        <node TEXT="RDB / AOF 持久化"/>
        <node TEXT="主从复制 / 哨兵 / Cluster"/>
        <node TEXT="过期删除策略"/>
        <node TEXT="内存淘汰策略"/>
      </node>
      <node TEXT="Redis 十大问题">
        <node TEXT="缓存穿透"/>
        <node TEXT="缓存击穿"/>
        <node TEXT="缓存雪崩"/>
        <node TEXT="双写一致性"/>
        <node TEXT="热 Key"/>
        <node TEXT="大 Key"/>
        <node TEXT="分布式锁"/>
        <node TEXT="高可用"/>
        <node TEXT="缓存预热"/>
        <node TEXT="缓存更新策略"/>
      </node>
      <node TEXT="Gate 4">
        <node TEXT="UPDATE 到落盘完整链路"/>
        <node TEXT="慢 SQL 两种改法"/>
        <node TEXT="双写一致性三种方案代价"/>
      </node>
    </node>
    <node TEXT="阶段五 MQ + 分布式 (W13-W17)" POSITION="left">
      <node TEXT="消息队列">
        <node TEXT="点对点 / 发布订阅模型"/>
        <node TEXT="持久化与确认机制"/>
        <node TEXT="幂等消费"/>
        <node TEXT="消息丢失三环节"/>
        <node TEXT="消息积压排查与扩容"/>
        <node TEXT="顺序消息 局部/全局"/>
        <node TEXT="延迟消息 订单超时"/>
        <node TEXT="死信队列"/>
      </node>
      <node TEXT="分布式基础">
        <node TEXT="CAP / BASE"/>
        <node TEXT="2PC / 3PC"/>
        <node TEXT="TCC"/>
        <node TEXT="Saga"/>
        <node TEXT="最终一致性"/>
        <node TEXT="分布式锁"/>
        <node TEXT="全局唯一 ID"/>
        <node TEXT="幂等设计"/>
        <node TEXT="分布式定时任务"/>
      </node>
      <node TEXT="微服务">
        <node TEXT="Spring Cloud Gateway"/>
        <node TEXT="OpenFeign"/>
        <node TEXT="Nacos 注册与配置"/>
        <node TEXT="Sentinel 限流熔断"/>
        <node TEXT="LoadBalancer"/>
        <node TEXT="Seata 分布式事务"/>
        <node TEXT="SkyWalking 链路追踪"/>
        <node TEXT="何时拆 何时不拆"/>
      </node>
      <node TEXT="Gate 5">
        <node TEXT="消息不丢失三端责任"/>
        <node TEXT="秒杀时序图标的隐患点"/>
        <node TEXT="为何选最终一致性+对账"/>
      </node>
    </node>
    <node TEXT="阶段六 工程能力与实战 (W18-W24)" POSITION="left">
      <node TEXT="Linux 与运维">
        <node TEXT="常用命令 / 文件权限"/>
        <node TEXT="top / ps -ef / free -h / df -h"/>
        <node TEXT="netstat -tunlp / ss -lntp"/>
        <node TEXT="grep / tail -f"/>
        <node TEXT="jstack / jmap / jstat / jcmd"/>
        <node TEXT="Shell 脚本"/>
      </node>
      <node TEXT="Docker">
        <node TEXT="镜像与容器"/>
        <node TEXT="Dockerfile"/>
        <node TEXT="Docker Compose"/>
        <node TEXT="容器网络 / 数据卷"/>
      </node>
      <node TEXT="网络基础">
        <node TEXT="HTTP / HTTPS"/>
        <node TEXT="TCP 三次握手四次挥手"/>
        <node TEXT="粘包与拆包"/>
        <node TEXT="DNS / CDN / WebSocket"/>
        <node TEXT="状态码 / RESTful 设计"/>
      </node>
      <node TEXT="工程化">
        <node TEXT="Git 分支管理"/>
        <node TEXT="Maven 依赖管理"/>
        <node TEXT="JUnit + Mockito"/>
        <node TEXT="CI/CD"/>
        <node TEXT="日志规范 / 统一异常"/>
        <node TEXT="设计模式"/>
      </node>
      <node TEXT="性能优化">
        <node TEXT="如何确定性能瓶颈"/>
        <node TEXT="压测方案设计"/>
        <node TEXT="CPU 飙高定位"/>
        <node TEXT="接口变慢排查"/>
        <node TEXT="连接池耗尽排查"/>
        <node TEXT="线程死锁分析"/>
        <node TEXT="JMeter"/>
      </node>
      <node TEXT="Gate 6">
        <node TEXT="CPU 飙高完整排查命令序列"/>
        <node TEXT="三次优化前后数据对比"/>
        <node TEXT="流量×10 先动哪里"/>
      </node>
    </node>
    <node TEXT="实战项目" POSITION="left">
      <node TEXT="项目一 电商后台管理系统 (模块化单体)">
        <node TEXT="库存生命周期 锁定/支付扣减/取消释放"/>
        <node TEXT="库存流水唯一键 防重复扣减释放"/>
        <node TEXT="幂等记录表 + 并发竞争处理"/>
        <node TEXT="支付流水 + 十步回调 + 异常支付"/>
        <node TEXT="Outbox 可靠事件投递"/>
        <node TEXT="优惠券并发控制 + 券状态机"/>
        <node TEXT="分层缓存策略 (延迟双删降级为实验)"/>
        <node TEXT="状态机 + 对账 + 操作审计"/>
        <node TEXT="可复现压测方案 + EXPLAIN ANALYZE"/>
      </node>
      <node TEXT="项目二 高并发交易系统 (3 服务分布式)">
        <node TEXT="Redis 预扣 + 预扣记录落库 (可恢复)"/>
        <node TEXT="DB 锁定/确认/释放 四动作"/>
        <node TEXT="库存五状态 + 恒等式对账"/>
        <node TEXT="预扣状态机 RESERVED/CONFIRMED/ROLLED_BACK/EXPIRED"/>
        <node TEXT="MQ 可靠投递 + 消息版本号顺序"/>
        <node TEXT="限购状态化 (非 SETNX)"/>
        <node TEXT="两种延迟消息分离 A/B"/>
        <node TEXT="异常支付与退款流程"/>
        <node TEXT="线程池隔离"/>
        <node TEXT="Redis 重建 REBUILDING"/>
        <node TEXT="三层容量测量 L1/L2/L3"/>
        <node TEXT="Seata 仅独立实验 AB/C"/>
      </node>
    </node>
  </node>
</map>