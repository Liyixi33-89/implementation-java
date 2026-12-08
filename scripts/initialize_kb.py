"""Create missing knowledge-base navigation; never overwrite user-authored files."""
from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MODULES = {
    '01-java-core': ('Java 基础', 'syntax oop collections generics exceptions io-nio reflection annotations lambda-stream examples'),
    '02-jvm': ('JVM', 'runtime-data-area class-loading garbage-collection memory-model jvm-tuning troubleshooting examples'),
    '03-concurrency': ('并发编程', 'thread-basics synchronized volatile juc locks thread-pool completable-future concurrent-collections atomic examples'),
    '04-database': ('数据库与缓存', 'mysql/architecture mysql/index mysql/transaction mysql/isolation mysql/lock mysql/sql-optimization mysql/master-slave mysql/jdbc mysql/examples redis/data-structures redis/persistence redis/cache redis/distributed-lock redis/high-availability redis/cache-consistency redis/examples'),
    '05-framework': ('Spring 生态', 'spring spring-boot spring-mvc spring-aop spring-transaction mybatis validation security examples'),
    '06-middleware': ('中间件', 'rocketmq kafka rabbitmq elasticsearch nginx examples'),
    '07-distributed-system': ('分布式系统', 'distributed-id distributed-lock distributed-transaction consistency idempotency service-discovery load-balancing rate-limiting circuit-breaker high-availability system-design'),
    '08-engineering': ('工程能力', 'design-patterns clean-code solid ddd unit-testing integration-testing git maven linux network docker ci-cd observability code-review'),
    '10-interview': ('面试与表达', 'java-core jvm concurrency mysql redis spring middleware distributed-system system-design project-experience'),
}
# id | directory | title | hours | prerequisite IDs | practice | acceptance
FOUNDATION = '''java-types|01-java-core/syntax|类型、数值与转换|2||实现金额边界和溢出检测|解释整型溢出、BigDecimal 构造与比较
java-control|01-java-core/syntax|控制流与方法|2|java-types|实现输入校验与批量计算|覆盖空输入、非法参数和终止条件
java-oop|01-java-core/oop|封装、继承与多态|3|java-control|用接口隔离支付渠道|替换实现不修改业务编排
java-equality|01-java-core/oop|equals 与 hashCode 契约|3|java-oop|实现不可变业务键并用于 HashSet|相等对象同哈希、冲突不误判
java-records|01-java-core/oop|不可变对象与 record|2|java-equality|设计不可变订单明细快照|解释浅不可变和可变 List 的风险
java-strings|01-java-core/syntax|String 与字符串处理|2|java-types|实现日志脱敏与格式化|理解不可变、equals 与字符串拼接边界
java-list|01-java-core/collections|List 与安全遍历|3|java-oop|实现购物车过滤和批量删除|不发生遍历删除异常、说明随机访问代价
java-map|01-java-core/collections|Map、Set 与业务去重|3|java-equality|按订单号去重、检测冲突|覆盖重复键、null、哈希冲突
java-hashmap|01-java-core/collections|HashMap 寻址与扩容|4|java-map|追踪 put 与 resize 调用链|按 JDK 21 解释容量、阈值与线程不安全
java-ordering|01-java-core/collections|Comparator 与有序集合|2|java-map|金额加订单号稳定排序|比较器自反、传递、不用减法导致溢出
java-lru|01-java-core/collections|LinkedHashMap 与 LRU|2|java-map|实现有限容量 LRU|命中更新顺序、淘汰正确、不宣称线程安全
java-generics|01-java-core/generics|泛型擦除与 PECS|3|java-oop|实现类型安全 copy 方法|说明 extends 读、super 写与擦除限制
java-exceptions|01-java-core/exceptions|异常设计与资源关闭|3|java-control|实现带 cause 的领域异常|try-with-resources 关闭、异常链不丢失
java-io|01-java-core/io-nio|文件 IO 与字符编码|3|java-exceptions|流式处理 UTF-8 CSV|覆盖中文、空行、文件不存在与资源关闭
java-nio|01-java-core/io-nio|Path、Files 与 NIO 模型|3|java-io|比较阻塞 IO 与 Selector 流程|不把非阻塞等同异步、说明 buffer 状态
java-reflection|01-java-core/reflection|反射与动态调用|3|java-oop|基于白名单调用策略实现|覆盖方法不存在、InvocationTargetException
java-annotations|01-java-core/annotations|注解与运行时解析|2|java-reflection|实现只读字段注解扫描|说明 Retention、Target、Inherited 范围
java-proxy|01-java-core/reflection|JDK 动态代理|3|java-reflection|给接口调用增加耗时记录|解释接口代理、异常透传、Object 方法处理
java-spi|01-java-core/reflection|ServiceLoader 与 SPI|2|java-oop|加载两个插件实现|解释 providers 文件及加载失败
java-lambda|01-java-core/lambda-stream|函数式接口与 Lambda|2|java-oop|用 Predicate 组合业务过滤|说明捕获变量约束和副作用
java-stream|01-java-core/lambda-stream|Stream 聚合与收集|3|java-lambda,java-map|按用户汇总订单金额|重复键策略显式、结果不修改原始集合
java-optional|01-java-core/lambda-stream|Optional 的适用边界|1|java-lambda|返回可选查询结果|区分 orElse 与 orElseGet、不滥用字段 Optional
eng-git|08-engineering/git|Git 基本工作流|2||完成分支、差异检查与冲突处理|不强推、不提交密钥、能解释提交粒度
eng-maven|08-engineering/maven|Maven 生命周期与依赖|3|eng-git|解读 dependency:tree|区分 scope、dependencyManagement、构建生命周期
eng-linux|08-engineering/linux|Linux 日志与进程诊断|3||在隔离环境定位端口与日志|说明命令含义和环境限制、不破坏主机
eng-http|08-engineering/network|HTTP 与 REST API|3||设计订单查询和错误响应|401/403、幂等方法、分页与协议边界
eng-junit|08-engineering/unit-testing|测试用例与 JUnit 思维|3|java-exceptions|为订单规则写参数化测试|覆盖正常、边界、失败，不只测 happy path
db-sql|04-database/mysql/architecture|SQL 与关系建模|4||设计用户订单表及查询|主外键、唯一约束、JOIN 和分页正确
db-jdbc|04-database/mysql/jdbc|JDBC 与本地事务|3|db-sql,java-exceptions|实现 preparedStatement 和事务回滚|无拼接注入、关闭资源、同连接提交回滚
eng-api|08-engineering/network|接口契约与输入校验|2|eng-http,java-exceptions|定义创建订单 DTO 和错误码|不信任客户端金额、明确重复请求行为
spring-intro|05-framework/spring|依赖注入与模块边界|3|java-oop,java-annotations|用构造器组装订单服务|依赖可替换、业务类不直接处理 HTTP
boot-intro|05-framework/spring-boot|Spring Boot 最小业务闭环|4|spring-intro,db-jdbc,eng-api|将内存订单规则接到 HTTP 与持久层|接口可测、异常统一、未引入依赖前不伪称可运行
eng-security|05-framework/security|认证、权限与敏感信息|3|eng-http,boot-intro|设计用户自己的订单访问规则|鉴权在服务端、越权被拒、日志无明文密码
eng-debug|08-engineering/code-review|调试与问题复盘|2|java-exceptions,eng-junit|复现一项 Bug 并写根因证据|修复前失败、修复后通过、保留边界说明'''
ADVANCED = '''jvm-memory|02-jvm/runtime-data-area|运行时数据区|java-oop
jvm-loading|02-jvm/class-loading|类加载与双亲委派|java-reflection
jvm-gc|02-jvm/garbage-collection|GC Roots、G1 与回收流程|jvm-memory
jvm-tuning|02-jvm/jvm-tuning|GC 日志与调优|jvm-gc
jvm-oom|02-jvm/troubleshooting|OOM 与引用链排查|jvm-tuning
concurrency-threads|03-concurrency/thread-basics|线程状态与任务模型|java-oop
concurrency-jmm|03-concurrency/volatile|JMM、happens-before 与 volatile|concurrency-threads
concurrency-monitor|03-concurrency/synchronized|synchronized 与监视器|concurrency-jmm
concurrency-aqs|03-concurrency/locks|AQS 与 ReentrantLock|concurrency-monitor
concurrency-atomic|03-concurrency/atomic|CAS 与原子类|concurrency-jmm
concurrency-queue|03-concurrency/juc|BlockingQueue 与资源边界|concurrency-monitor,java-list
concurrency-thread-pool|03-concurrency/thread-pool|线程池执行流程与拒绝策略|concurrency-threads,concurrency-queue
concurrency-future|03-concurrency/completable-future|CompletableFuture 与超时|concurrency-thread-pool
concurrency-map|03-concurrency/concurrent-collections|ConcurrentHashMap|java-hashmap,concurrency-atomic
mysql-index|04-database/mysql/index|B+Tree 与执行计划|db-sql
mysql-mvcc|04-database/mysql/isolation|隔离级别与 MVCC|db-jdbc
mysql-lock|04-database/mysql/lock|行锁、死锁与条件更新|mysql-mvcc
mysql-optimize|04-database/mysql/sql-optimization|慢 SQL 与深分页|mysql-index
mysql-replication|04-database/mysql/master-slave|复制与读写分离实验|mysql-mvcc
redis-structures|04-database/redis/data-structures|Redis 数据类型与编码|java-map
redis-persistence|04-database/redis/persistence|RDB、AOF 与丢失窗口|redis-structures
redis-cache|04-database/redis/cache|Cache Aside 与缓存故障|redis-structures
redis-consistency|04-database/redis/cache-consistency|缓存失效与一致性边界|redis-cache
redis-ha|04-database/redis/high-availability|哨兵与 Cluster|redis-persistence
spring-bean|05-framework/spring|Bean 生命周期与扩展点|spring-intro
spring-aop|05-framework/spring-aop|代理边界与切面|java-proxy,spring-bean
spring-transaction|05-framework/spring-transaction|事务传播与失效排查|spring-aop,db-jdbc
boot-config|05-framework/spring-boot|自动配置与 Starter|spring-bean
spring-mvc|05-framework/spring-mvc|请求处理链|boot-intro
mybatis-execution|05-framework/mybatis|Mapper 代理与 SQL 执行|java-proxy,db-jdbc
spring-validation|05-framework/validation|参数与业务校验|eng-api
mq-rocketmq|06-middleware/rocketmq|RocketMQ 5 消费与可靠投递|db-jdbc
mq-kafka|06-middleware/kafka|Kafka 模型比较|mq-rocketmq
mq-rabbitmq|06-middleware/rabbitmq|RabbitMQ 模型比较|mq-rocketmq
middleware-es|06-middleware/elasticsearch|检索与倒排索引拓展|mysql-index
middleware-nginx|06-middleware/nginx|反向代理与入口治理|eng-http
dist-id|07-distributed-system/distributed-id|全局 ID 与时钟回拨|java-types
dist-lock|07-distributed-system/distributed-lock|Redis 锁、租约与 fencing|redis-structures,concurrency-aqs
dist-idempotency|07-distributed-system/idempotency|事务性幂等与请求指纹|db-jdbc,mysql-lock
dist-consistency|07-distributed-system/consistency|Outbox、补偿与对账|mq-rocketmq,dist-idempotency
dist-transaction|07-distributed-system/distributed-transaction|AT、TCC 与 Saga 实验|dist-consistency
dist-discovery|07-distributed-system/service-discovery|注册发现与配置|eng-http
dist-balancing|07-distributed-system/load-balancing|负载均衡与路由|dist-discovery
dist-limit|07-distributed-system/rate-limiting|容量、限流与背压|concurrency-thread-pool
dist-breaker|07-distributed-system/circuit-breaker|熔断、超时与隔离|dist-limit,concurrency-future
dist-ha|07-distributed-system/high-availability|高可用与恢复目标|dist-consistency
dist-design|07-distributed-system/system-design|预扣状态、恢复与重建|dist-consistency,dist-breaker
eng-patterns|08-engineering/design-patterns|策略、工厂与状态机|java-oop
eng-clean|08-engineering/clean-code|可读性与异常边界|java-exceptions
eng-solid|08-engineering/solid|依赖倒置与职责划分|java-oop
eng-ddd|08-engineering/ddd|领域规则与用例编排|eng-solid
eng-it|08-engineering/integration-testing|真实数据库集成测试|eng-junit,db-jdbc
eng-docker|08-engineering/docker|容器与 Compose|eng-linux
eng-ci|08-engineering/ci-cd|质量门禁与持续集成|eng-git,eng-junit
eng-observe|08-engineering/observability|TraceId、指标与压测证据|eng-debug,concurrency-thread-pool'''


def put(relative: str, text: str) -> None:
    path = ROOT / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists():
        path.write_text(text.rstrip() + '\n', encoding='utf-8')


def topics() -> list[dict]:
    result = []
    for line in FOUNDATION.splitlines():
        ident, directory, title, hours, deps, practice, gate = line.split('|')
        result.append(dict(id=ident, directory=directory, path=f'{directory}/{ident}.md',
                           title=title, hours=int(hours), prerequisites=deps.split(',') if deps else [],
                           target='L3', phase=1, priority='high', practice=practice, acceptance=gate))
    for line in ADVANCED.splitlines():
        ident, directory, title, deps = line.split('|')
        extension = ident in {'mq-kafka', 'mq-rabbitmq', 'middleware-es', 'mysql-replication', 'dist-transaction'}
        result.append(dict(id=ident, directory=directory, path=f'{directory}/{ident}.md',
                           title=title, hours=4, prerequisites=deps.split(','), target='L4' if ident in
                           {'jvm-oom', 'mysql-lock', 'dist-design', 'eng-observe'} else 'L3',
                           phase=4 if extension else 2 if ident.startswith(('jvm-', 'concurrency-', 'mysql-', 'redis-', 'spring-')) else 3,
                           priority='low' if extension else 'high', practice='按正文约束实现练习；正文尚未交付时先不启动',
                           acceptance='完成原理追问、独立实现与边界测试，记录真实证据'))
    for item in result:
        item['content_status'] = 'reviewed' if (ROOT / item['path']).exists() else 'planned'
    return result


def navigation(items: list[dict]) -> None:
    for module, (title, branches) in MODULES.items():
        lines = [f'# {title}', '', '当前入口是模块规划索引。标记 planned 的主题尚无正文，不代表已学习或已验证。', '',
                 '先看前置 ID，再选择单主题正文；个人状态统一登记在 [学习进度](../00-overview/learning-progress.md)。', '',
                 '## 子目录', '']
        for branch in branches.split():
            lines.append(f'- [{branch}]({branch}/README.md)')
            parent = Path(branch).parent
            if str(parent) != '.':
                put(f'{module}/{parent}/README.md', f'# {parent}\n\n返回 [模块索引](../README.md)。\n\n' +
                    '\n'.join(f'- [{Path(b).name}]({Path(b).name}/README.md)' for b in branches.split() if str(Path(b).parent) == str(parent)))
            depth = len(Path(branch).parts)
            back = '../' * depth + 'README.md'
            selected = [item for item in items if item['directory'] == f'{module}/{branch}']
            child = [f'# {title} / {branch}', '', f'[返回模块]({back})', '']
            for item in selected:
                exists = (ROOT / item['path']).exists()
                child.append(f'- `{item["id"]}` — [{item["title"]}]({Path(item["path"]).name})（reviewed）' if exists else
                             f'- `{item["id"]}` — {item["title"]}（planned，目标 {item["target"]}）')
                child.append(f'  - 前置：{", ".join(item["prerequisites"]) or "无"}；预计 {item["hours"]}h；练习：{item["practice"]}。')
            if not selected:
                child += ['这是拓展/实践导航，不是已交付知识正文。新增内容先登记稳定 ID 并套用知识模板。']
            if branch == 'memory-model' and module == '02-jvm':
                child += ['', 'JVM 数据区不等于 JMM。JMM 主知识归属 [volatile 索引](../../03-concurrency/volatile/README.md)，这里仅交叉引用。']
            if branch == 'redis/distributed-lock':
                child += ['', '分布式锁主文档归属 [分布式锁模块](../../../07-distributed-system/distributed-lock/README.md)，这里不再重复解释。']
            put(f'{module}/{branch}/README.md', '\n'.join(child))
        lines += ['', '## 主题目录', '', '| ID | 主题 | 内容 | 目标 |', '| --- | --- | --- | --- |']
        for item in items:
            if item['directory'].startswith(module + '/'):
                path = Path(item['path']).relative_to(module).as_posix() if (ROOT / item['path']).exists() else Path(item['directory']).relative_to(module).as_posix() + '/README.md'
                lines.append(f'| `{item["id"]}` | [{item["title"]}]({path}) | {item["content_status"]} | {item["target"]} |')
        if module == '01-java-core':
            lines += ['', '[第一阶段详细清单](foundation-checklist.md) · [运行示例](examples/README.md)']
        if module == '10-interview':
            lines += ['', '[基础追问与验收](java-core/questions.md) · [项目表达](project-experience/questions.md)']
        put(f'{module}/README.md', '\n'.join(lines))


def tracking(items: list[dict]) -> None:
    put('00-overview/topic-catalog.json', json.dumps({'schema_version': 1, 'topics': items}, ensure_ascii=False, indent=2))
    lines = ['# 学习进度（个人状态唯一真源）', '',
             '初始状态全部 not-started/L0。内容已生成、示例已运行都不代表用户已验收。', '',
             '五态：not-started → learning → practicing → reviewing → completed。复习时 completed → reviewing。',
             'L0 未评估；L1 概念；L2 原理；L3 独立编码；L4 故障分析。完成需满足主题目标等级与验收证据。', '',
             '| 主题 ID | 状态 | 等级 | 最后复习 | 证据路径 |', '| --- | --- | --- | --- | --- |']
    lines += [f'| {item["id"]} | not-started | L0 | - | - |' for item in items]
    lines += ['', '## 当前建议任务（未完成）', '', '- [ ] 阅读能力路线与基础清单，做起点诊断',
              '- [ ] 完成 java-types 练习与边界测试', '- [ ] 验收 java-equality 的键契约',
              '- [ ] 填写第一份真实证据，不凭阅读打勾', '', '## 未解决问题', '',
              '- 未有个人验收记录；其余 planned 主题需逐步撰写。',
              '- MySQL、Redis、Spring、MQ 的真实集成与压测尚未执行。',
              '- 历史项目草案的恢复窗口待实施前评审，详见项目索引。']
    put('00-overview/learning-progress.md', '\n'.join(lines))
    detailed = ['# 第一阶段：Java 基础详细知识清单', '',
                '本清单按能力链路覆盖 Java 与接口开发前置，不只罗列语法。主元数据在主题目录，个人状态在进度表。', '',
                '目标：独立完成常规业务接口，解释执行过程，证明错误输入、资源关闭、权限与事务行为正确。', '',
                '| ID | 主题 | 前置 ID | 学时预算 | 实战练习 | 验收要点 |', '| --- | --- | --- | --- | --- | --- |']
    for item in items:
        if item['phase'] == 1:
            detailed.append(f'| `{item["id"]}` | {item["title"]} | {", ".join(item["prerequisites"]) or "无"} | {item["hours"]} | {item["practice"]} | {item["acceptance"]} |')
    detailed += ['', '## 顺序与交付', '',
                 '语言链：类型 → 控制流 → OOP → 键契约 → 集合 → 泛型/异常 → IO/反射/注解/Stream。',
                 '接口链：Git/Maven/HTTP/SQL → JDBC/测试 → 最小 Spring Boot → 权限 → 项目一基础切片。',
                 '基础阶段不要求读完 HashMap 源码或掌握所有 JVM；源码深挖放阶段二，先保证使用正确。', '',
                 'Gate：独立实现用户自己的订单查询；参数错误明确返回、资源关闭、唯一约束防重、失败不产生半成品；能解释关键代码并提供测试证据。', '',
                 '学时为规划预算，不是实测；可缩小 UI/统计范围，不能省异常测试。']
    put('01-java-core/foundation-checklist.md', '\n'.join(detailed))


def ai_files() -> None:
    rules = {
        'documentation': '一文一主题，十二节齐全；稳定 ID + 前置 ID；主概念只一份。新增正文同步目录/索引，planned 不冒充成稿。使用相对链接；示例、目标与实测分开。',
        'code-style': 'JDK 21、UTF-8、零依赖优先。Java 命名与职责清晰、边界测试、资源及时关闭；线程池有上限与退出。无授权不引入依赖，禁止长时间压测和敏感数据。',
        'learning-mode': '先起点诊断，检查前置；概念→原理→代码。先给问题与约束，让学习者独立实现，再逐级提示。阅读/运行示例不能代表验收通过。',
        'review-mode': '按目标等级评审：代码、边界测试、原理追问、失败恢复、证据。指出严重程度、复现方式、改法和剩余风险；没有实际结果就写未验证。',
    }
    for name, text in rules.items():
        put(f'.ai/rules/{name}.md', f'# {name}\n\n{text}\n\n以根 AGENTS.md 与 CONTRIBUTING.md 的状态和验证约定为准。')
    prompts = {
        'explain-topic': '先读取稳定主题 ID、前置与主知识文档。按十二节模板讲一个主题；先诊断缺失前置，说明版本、边界与可运行示例。不要同时展开锁、CAS、AQS、线程池。',
        'generate-example': '为指定主题生成最小 JDK 21 示例与边界测试。先给输入输出/退出限制，不装依赖。登记 examples.json，实际编译运行后才报告 verified，不替用户完成学习。',
        'generate-exercise': '读取目标能力与前置，设计基础/进阶/故障三档练习，给验收断言和限时范围。先不要给完整答案；明确代码路径和证据模板。',
        'review-knowledge': '依据主题目标做五个原理追问、一次独立编码、一次失败定位。核对真实证据，给等级建议和未解问题；用户确认验收后才更新进度。',
    }
    for name, text in prompts.items():
        put(f'.ai/prompts/{name}.md', f'# {name}\n\n{text}\n\n输入：主题 ID、学习起点、环境限制、已有证据路径。输出：本轮任务、验收方法、剩余边界。')


def main() -> None:
    items = topics()
    ai_files()
    navigation(items)
    tracking(items)
    print(f'Initialized missing indexes: {len(items)} topics, {sum(t["phase"] == 1 for t in items)} foundation topics. Existing files preserved.')


if __name__ == '__main__':
    main()
