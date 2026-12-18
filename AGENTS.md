# Java Backend Growth：Agent 工作约定

## 定位与读取顺序

本仓库帮助 Java 后端工程师从初级进阶到中级，是知识、实践、能力三层知识库，不是已完成的生产系统。

1. 先读根 `README.md`、`00-overview/learning-roadmap.md`。
2. 再读目标模块 `README.md`、`00-overview/topic-catalog.json` 中对应主题。
3. 按需读取知识正文、项目设计与示例；不要把整个仓库一次加载为上下文。
4. `docs/` 是历史设计草案，可能有矛盾和示例数字；当前规则、概念归属和验收以新目录为准。

## 冲突优先级

当仓库内资料互相矛盾时，按以下顺序取高优先级：

1. `AGENTS.md`、`CONTRIBUTING.md`、`00-overview/learning-roadmap.md`（规则与当前路线）。
2. `00-overview/` 下的 能力矩阵 / 进度 / 主题目录。
3. 各模块 `README.md` 与已审阅的单主题正文。
4. `09-projects/` 的项目入口与代码。
5. `docs/` 下的历史资料（含 v2/v3 项目蓝图、审查响应）——只作为设计参考，**不得**覆盖第 1-4 项。

具体冲突示例：
- 历史文档写 24 周、两项目并行、具体 W 周次 → 以当前四阶段路线与项目递进顺序为准。
- 历史文档写"恒等式任意时刻成立""DuplicateKey 一律当成功" → 以 `09-projects/legacy-review.md` 与 v3 修订后的描述为准。
- 任何文档里的 QPS/P99/性能比例 → 未标记实测证据的一律视为待测假设，不能当结论。

## 学习与文档

- 按能力路线与前置 ID 学习；缺少前置时先做诊断，不跳过关键基础。
- 解释顺序：概念 → 原理 → 执行流程 → 代码 → 异常边界 → 验收。
- 新主题采用 `.ai/templates/knowledge-template.md` 的十二节与元数据；一文一主题。
- `id` 为全局稳定 ID；`prerequisites` 引用 ID，不写不存在的模糊路径。
- 主知识只维护一份；跨模块通过链接引用。Redis 锁实现归 `07-distributed-system/distributed-lock/`，JMM 归 `03-concurrency/volatile/`。
- 新增主题同步 `topic-catalog.json`、模块及子目录索引、学习进度表；使用相对路径链接。
- 目录存在不等于主题已写；规划入口必须明确标记 planned，不使用空正文冒充交付。
- 配套规则见 `.ai/rules/`，任务提示词见 `.ai/prompts/`。

## 代码与验证

- 当前基线 JDK 21，示例优先零外部依赖；第三方依赖须用户确认后再引入。
- 必须实际编译、运行核心测试；伪代码显式标注，不能标记 verified。
- 并发、事务、支付、分布式场景必须说明中间态、幂等键、超时未知结果、补偿与恢复边界。
- 禁止伪造压测数字、测试报告、学习等级或已完成状态。
- 不把所有 `DuplicateKeyException` 当业务成功；先核对幂等键、请求内容和既有业务结果。
- `afterCommit` 不等于可靠投递；Outbox 仍可能重复投递，消费端需事务性幂等。
- 校验命令：`python -B scripts/validate_kb.py`；示例测试：`python -B scripts/run_examples.py`。
- 不默认安装工具、创建远端仓库、强推、删除历史文件或改动工作区外配置。

## 学习进度

状态：`not-started → learning → practicing → reviewing → completed`。完成后可进入 reviewing 复习。

等级：L0 未评估；L1 知道概念；L2 解释原理；L3 独立实现；L4 定位并修复实际问题。

`learning-progress.md` 是个人状态唯一真源；主题正文只记录内容成熟度，不重复维护个人状态。
只有验收通过、证据文件存在且记录命令/环境/结果后才能 completed。代码测试通过不代表用户学会，默认所有个人状态 not-started/L0。
阶段完成后更新进度、复盘、未解决问题和下一步任务；禁止静默替用户打勾。
