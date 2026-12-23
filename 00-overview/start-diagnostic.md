# 起步诊断与学习启动条件

## 一、现在能不能开始学

能。先按 [主题目录](topic-catalog.json) 查当前正文和前置 ID，不必通读全库。目录里的内容状态不是个人验收进度。

但**不是所有人都从第一篇开始**。先做诊断，再决定起点。

## 二、起点诊断（约 3 小时，一次做完）

不看资料，逐项作答并写下来。每题 0-2 分：0 完全不会、1 说得零散、2 能完整讲清。

| # | 题 | 对应主题 |
| --- | --- | --- |
| 1 | `new BigDecimal("1.0").equals(new BigDecimal("1.00"))` 是什么？为什么？ | java-types |
| 2 | 为什么重写 equals 必须重写 hashCode？ | java-equality |
| 3 | 增强 for 里删除元素为什么会抛异常？ | java-list |
| 4 | `ArrayList` 与 `LinkedList` 各自慢在哪一步？ | java-list |
| 5 | 接口和抽象类怎么选？ | java-oop |
| 6 | 受检异常和非受检异常怎么选？ | java-exceptions |
| 7 | try-with-resources 解决了什么？ | java-exceptions |
| 8 | `? extends T` 和 `? super T` 怎么用？ | java-generics |
| 9 | HashMap 容量为什么常是 2 的幂？ | java-hashmap |
| 10 | 线程池核心线程满了、队列满了、最大线程也满了，分别发生什么？ | concurrency-thread-pool |
| 11 | 联合索引 `(a,b,c)` 在 `WHERE a=1 AND c=3` 下用到几列？ | mysql-index |
| 12 | 缓存与数据库双写，你选哪种？脏窗口多大？ | redis-cache |

判定：

- **0-8 分**：从 `java-control` 起按清单顺序走，不跳。
- **9-16 分**：可从 `java-map` 或 `java-exceptions` 起，先补低分项。
- **17-24 分**：可跳到阶段二入口（`jvm-memory` / `concurrency-thread-pool` / `mysql-index`）。

分数写进 [学习进度](learning-progress.md) 的备注或第一份证据，不要只存在脑子里。

## 三、启动前四项就绪检查

| 项 | 通过标准 | 命令 |
| --- | --- | --- |
| 环境 | JDK 21、Python 3.10+ 可用 | `javac -version; python --version` |
| 结构 | 主题目录、索引、进度表和链接一致 | `python -B scripts/validate_kb.py` |
| 示例 | 全部已登记示例编译运行通过 | `python -B scripts/run_examples.py` |
| 门禁 | 违规样本确实失败 | `python -B scripts/test_validate_kb.py` |

四项全绿即可开工。任一项失败先修工具，不要带病学习。

## 四、第一周做什么

1. 做上面的诊断，记录分数与起始主题。
2. 从 `learning-progress.md` 把 1-2 个主题改为 `learning`（不要改 completed）。
3. 按 `learning-mode.md` 的六步循环走完第一篇，产出：代码 + 边界测试 + 证据文件。
4. 周日按 `weekly-plan.md` 复盘，写清"哪里出错、怎么发现的、还有哪个疑问"。

一周只求一篇真正闭环，不求篇数。

## 五、什么情况算"进入学习阶段"

同时满足：

- 四项就绪检查全绿；
- 诊断完成并有起始主题；
- 至少一个主题状态为 `learning`（不是 `completed`）；
- 第一篇的证据文件已创建（可以是空模板，但必须有路径）。

## 六、什么情况要停下补规则

出现以下任一，说明规则还不够用，先补规则再继续：

- 同一类问题连续两次评审结论不一致；
- 出现无法判定的状态（例如"改了代码但没重跑测试该算什么"）；
- 需要引入第三方依赖或外部服务，但没有对应的准入规则；
- 门禁放过了明显错误（说明检查项缺失，要补反向测试）。

补规则时先加一条反向测试，证明漏洞存在，再改规则。否则规则会越补越松。