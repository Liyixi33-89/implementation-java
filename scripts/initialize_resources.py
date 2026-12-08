"""Seed curated reference and interview indexes; preserve existing documents."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FILES = {
    '11-resources/README.md': '# 资料导航\n\n[书籍](books.md) · [官方文档](official-docs.md) · [文章](articles.md) · [源码](source-code.md) · [工具](tools.md)\n\n官方优先，按 JDK/框架版本核对。当前外部 URL 未在线抓取验证，不宣称始终有效。',
    '11-resources/books.md': '# 书籍与取舍\n\n| 资料 | 使用目的 | 注意 |\n| --- | --- | --- |\n| Effective Java 第三版 | API、对象契约、泛型与异常 | 部分新 API 需对照 JDK 21 |\n| 深入理解 Java 虚拟机 第三版 | 数据区、GC、排障 | 收集器细节需看当前 JDK |\n| Java Concurrency in Practice | 并发设计原则 | 不是虚拟线程最新手册 |\n| MySQL 官方手册 + 数据密集型应用系统设计 | 数据一致性与故障取舍 | 不把理论方案当完成实现 |\n\n按主题阅读，不要求从头背完全部书。',
    '11-resources/official-docs.md': '# 官方文档（版本入口）\n\n- [JDK 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/)\n- [JLS 21](https://docs.oracle.com/javase/specs/jls/se21/html/)\n- [Spring Boot 文档](https://docs.spring.io/spring-boot/reference/)\n- [Spring Framework 文档](https://docs.spring.io/spring-framework/reference/)\n- [MyBatis](https://mybatis.org/mybatis-3/)\n- [MySQL 8.0 手册](https://dev.mysql.com/doc/refman/8.0/en/)\n- [Redis 文档](https://redis.io/docs/latest/)\n- [RocketMQ 文档](https://rocketmq.apache.org/docs/)\n\n实施时固定组件/客户端版本，不混用 gRPC 与旧 remoting 示例。本文只提供入口，未在线核验页面内容。',
    '11-resources/articles.md': '# 文章收录规则\n\n当前不批量收录未经阅读的博客链接。每条新增需记录主题 ID、标题、URL、作者、适用版本、阅读结论、与官方源码核对情况。\n\n格式：主题 / 来源 / 版本 / 核心论点 / 已验证边界 / 争议或待核验点。',
    '11-resources/source-code.md': '# 源码阅读入口\n\n- [OpenJDK jdk21u](https://github.com/openjdk/jdk21u)：HashMap、ThreadPoolExecutor、AbstractQueuedSynchronizer。\n- [Spring Framework](https://github.com/spring-projects/spring-framework)：BeanFactory、代理、TransactionInterceptor。\n- [MyBatis](https://github.com/mybatis/mybatis-3)：MapperProxy、Executor。\n- [RocketMQ](https://github.com/apache/rocketmq)：注意与所选 SDK 版本匹配。\n\n记录 tag/commit、入口方法、执行链、测试验证；不只抄类名。',
    '11-resources/tools.md': '# 工具\n\nP0：JDK 21 java/javac、Python 3.10+、Git。初始检查无需 Maven/数据库。\n\n后续按授权引入：Maven、JUnit/Mockito、MySQL、Redis、Docker、RocketMQ、JMeter、MAT、jcmd/jstack、Arthas。\n\nheap dump、容器删除、压力测试可能影响机器或泄露数据，必须在隔离环境和明确授权范围进行。',
    '10-interview/java-core/questions.md': '# Java 基础追问（配合实际代码验收）\n\n| 问题 | 合格要点 | 动手验证 |\n| --- | --- | --- |\n| 为什么 equals/hashCode 一起重写？ | 相等对象同 hash，同 hash 不必相等 | 用不可变键与冲突值测试 |\n| 可变键有什么问题？ | 插入后哈希改变，查询路径不一致 | EqualityDemo 并独立解释 |\n| ArrayList 与 LinkedList 如何选？ | 数组访问/移位、链表定位、真实负载 | 不凭微基准一句话选型 |\n| remove(1) 与 remove(Integer.valueOf(1))？ | 索引与值重载 | CollectionsDemo |\n| 泛型 extends/super 如何选？ | producer extends、consumer super | 实现 copy 并编译 |\n| double 为什么不适合金额？ | 二进制近似、舍入与币种政策 | NumericDemo |\n| try-with-resources 解决什么？ | 自动关闭、异常链与 suppressed | 关闭失败反例 |\n| Stream 的重复 key 怎么处理？ | merge 策略必须显式 | 用户金额聚合 |\n| JDK 代理的限制？ | 接口、异常透传、Object 方法 | 独立接口代理 |\n| Optional 是否到处都用？ | 返回可选值，不滥用字段/参数 | orElseGet 懒执行 |\n\n不靠背答案打勾；至少一个独立练习 + 一个异常追问达标。',
    '10-interview/project-experience/questions.md': '# 项目表达与场景验收\n\n1. 当前交付到哪里？先区分规则 Demo、框架集成和真实部署。\n2. 哪个数据源是事实？跨组件不能假装同事务。\n3. 相同 requestId 不同参数怎么办？指纹冲突拒绝。\n4. 超时为什么不能直接当失败？先查已提交事实。\n5. 支付与取消竞争如何保证合法赢家？条件状态迁移、异常支付退款。\n6. Outbox 为什么仍会重复？消息已送但标记前宕机。\n7. 旧 worker 失去租约还能写数据吗？下游 fencing 拒绝。\n8. 什么是真实容量？接受请求、完成业务和拒绝速率分别统计。\n9. 如何重建 Redis？冻结全部写入、fencing、收敛在途、核对事实。\n10. 故障演练发现的最大限制是什么？引用实际证据，不编故事。\n\n讲述按背景、规则、时序、失败恢复、证据、取舍、下一步展开。',
    'scripts/README.md': '# 知识库工具\n\n- `python -B scripts/validate_kb.py`：离线校验 ID、前置、十二节、索引、链接、状态与证据。\n- `python -B scripts/run_examples.py`：JDK 21 编译运行全部登记示例，临时产物自动清理。\n- `python -B scripts/initialize_kb.py`：仅创建缺失导航/清单，不覆盖已有文件；新增主题仍需按贡献规范更新。\n- `python -B scripts/initialize_projects.py`：创建缺失项目入口，不冒充完整实现。\n- `python -B scripts/initialize_resources.py`：创建缺失资料/面试入口。\n\n初始化工具是维护辅助，不用反复运行代替内容评审。校验不能证明语义正确或学习者已经掌握。',
}


def main() -> None:
    for relative, text in FILES.items():
        path = ROOT / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        if not path.exists():
            path.write_text(text.rstrip() + '\n', encoding='utf-8')
    print(f'Initialized {len(FILES)} missing reference/interview/tool indexes.')


if __name__ == '__main__':
    main()
