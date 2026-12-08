# 贡献与知识库质量规范

## 新增主题

1. 在 `00-overview/topic-catalog.json` 登记稳定 `id`、模块、目标路径、前置 ID、目标等级。
2. 检查 `00-overview/glossary.md` 的概念归属，避免重复解释。
3. 采用 `.ai/templates/knowledge-template.md`：元数据 + 固定十二节。
4. 同步所属模块/子目录 README 和 `learning-progress.md`（个人状态默认 not-started/L0）。
5. 示例放主题或模块 `examples/`，写运行命令和预期行为，登记 `scripts/examples.json`。
6. 执行两条校验命令，记录实际结果；未运行只能标注 unverified。

## 元数据约定

必填：`title`、`id`、`category`、`level`（foundation/intermediate/extension）、`content_status`（draft/reviewed）、`verification`（unverified/verified）、`priority`（high/medium/low）、`prerequisites`（稳定 ID 数组）、`tags`、`estimated_hours`。

为零依赖检查可读，数组使用 JSON 风格单行数组，如 `prerequisites: ["java-types"]`。个人学习状态不放正文元数据，而集中在进度表；这避免同一主题两处“完成状态”漂移。

`planned` 只用于主题目录：尚无正文、不创建空题库。模板文件不算主题。

## 内容验收

- 一文一个主题；目标可观察、前置可检索。
- 原理不止列名词；流程图/调用链注明 JDK 或产品版本。
- 至少一个可运行例子、一个独立练习、失败/边界场景与验收。
- 参考官方文档/源码，标注版本；无网络核验时不要宣称链接已在线验证。
- 并发实验要可重复，有超时退出；禁止在本机无限 OOM、无边界压测。
- 区分“设计目标”“教学示例”“实测结果”，禁止虚构 QPS、测试覆盖率、个人经历。

## 进度与证据

按 `AGENTS.md` 的五态与 L0-L4 定义。completed 必须满足主题目标等级及全部验收，有真实证据路径、最后复习日期。

证据文件记录：日期、主题 ID、环境版本、运行命令、实际退出码/关键输出、边界覆盖、练习结果、口头追问、结论、未解决问题。填写 `.ai/templates/review-template.md`，保存到 `00-overview/evidence/`，不得填造假的结果。

## Git 与安全

小批量提交，一个提交聚焦一类知识或一个练习。不要提交 tokens、密码、真实用户信息、数据库文件、heap dump 或构建产物。源文件/Markdown UTF-8；PS5 脚本若需要中文必须保证 BOM，本仓库校验工具优先 Python。

PR/提交说明包含变化、验证命令、真实结果、遗留边界。历史设计只做风险登记，不无授权覆盖用户原稿。
