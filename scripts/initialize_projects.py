"""Create explicit project entrypoints without claiming a full implementation."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROJECTS = {
    'project-01-order-system': ('用户与订单管理系统', '阶段一基础切片，阶段三业务可靠性', 'OrderLifecycleDemo',
        '用户自己的订单、商品/SKU、available/locked 生命周期、支付取消竞争；后续本地事务、券与 Outbox。',
        '模块化单体；所有写操作同数据源，本地事务包含状态、库存、流水、幂等结果。'),
    'project-02-high-concurrency-order': ('高并发订单系统', '阶段二局部练习，阶段三至四综合', 'ReservationDemo',
        '可靠预扣事实、请求幂等、锁定/确认/释放、重复/乱序消息、补偿、对账与重建。',
        '先单体建模再三业务服务；MQ 至少一次，Redis 非权威资金/库存账本，不假装跨系统原子。'),
    'project-03-task-platform': ('分布式任务调度平台', '阶段四选做，主订单项目验收后实施', 'TaskLeaseDemo',
        '任务注册、有限执行、重试、运行日志、超时、租约/fencing 与恢复。',
        '先单进程任务状态机，再 DB 抢占与租约；旧执行者失去 token 后不得提交结果。'),
    'extension-config-platform': ('配置与服务治理拓展', 'P2，非中级主线硬性项目', 'ConfigVersionDemo',
        '配置版本、发布回滚、校验、审计、客户端缓存与订阅。',
        '先单机版本化配置，再分布式订阅；只做扩展，不默认引入注册中心全家桶。'),
}


def put(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists():
        path.write_text(content.rstrip() + '\n', encoding='utf-8')


def main() -> None:
    for slug, (name, phase, demo, scope, architecture) in PROJECTS.items():
        base = ROOT / '09-projects' / slug
        docs = {
            '01-requirements/product-requirements.md': f'# {name}：需求\n\n状态：planned（完整系统尚未实现）。\n\n目标能力：{phase}。\n\nP0：{scope}\n\n非目标：真实支付、多机房、高吞吐承诺；首先交付可测试规则与失败路径。\n\n验收入口：演示用例、权限拒绝、边界测试、故障恢复、真实报告。',
            '01-requirements/business-rules.md': '# 业务规则\n\n实施前冻结：角色与数据权限、状态迁移、幂等键/请求指纹、限购和取消规则、时间语义、异常恢复责任。\n\n不变量：资源不为负、重复动作不重复生效、过期执行者不能提交、未知超时先查询事实。\n\n规则变更需更新测试和技术决策，不允许只改状态字符串。',
            '02-architecture/architecture.md': f'# 架构\n\n{architecture}\n\n当前代码为单进程规则切片（含 WAL + HTTP 端点）；真实 MySQL/MQ 与跨进程部署尚未实现。\n\n实施设计需画正常、重复、超时、宕机、补偿五条时序，标数据所有者与事务边界。',
            '02-architecture/database-design.md': '# 数据库设计任务\n\n状态：planned；最小代码目前内存存储，不冒充 DB 事务。\n\n交付要求：实体与字段、主外键/唯一约束、查询对应索引、状态/幂等记录、事件 Outbox、任务租约、审计/对账记录。\n\n用真实数据库验证唯一约束竞争、事务回滚、锁等待，不以 H2 替代 MySQL 并发语义。',
            '02-architecture/api-design.md': '# API 与事件契约任务\n\n状态：planned；示例当前没有 HTTP 端点。\n\n定义请求校验、认证权限、requestId/请求指纹、状态查询、错误码；接受异步请求后应可查询最终结果。\n\n事件含 eventId、业务号、版本、时间与 TraceId；版本缺口重试/回查，不让旧事件覆盖新状态。',
            '03-implementation/phase-01-basic.md': f'# 基础切片\n\n运行 `java 09-projects/{slug}/code/{demo}.java`；或统一 examples 检查。\n\n当前交付：内存规则与显式断言；下一步独立拆出 domain 与测试，补输入校验。\n\nGate：合法、非法、重复、过期动作都有行为断言，线程/资源可退出。',
            '03-implementation/phase-02-order.md': '# 业务状态切片\n\n按需求定义不可逆动作和业务终态，编写条件迁移/版本校验测试。\n\nGate：支付取消或任务完成超时竞争只有合法赢家；重复动作不重复消耗资源。完整实现 planned。',
            '03-implementation/phase-03-inventory.md': '# 资源与数据切片\n\n将内存资源模型接到真实数据库，记录每次资源变动业务号及状态。\n\nGate：本地事务同时提交资源/状态/流水；失败无半成品，单号重放结果可核对。',
            '03-implementation/phase-04-mq.md': '# 消息与任务切片\n\n不强制每个项目引入 MQ：订单可靠事件用 Outbox，任务/配置平台先轮询。引入 MQ 时固定产品/客户端版本。\n\nGate：投递成功后标记失败允许重复；消费者幂等和业务变更同事务；缺失/乱序事件可恢复。',
            '03-implementation/phase-05-optimization.md': '# 性能与故障治理切片\n\n先测基线，再定位瓶颈；同业务语义比较优化前后，区分接受请求速率与完成业务速率。\n\nGate：实际环境/数据/并发/时长记录完整，故障演练结束后业务状态收敛。',
            '04-testing/test-cases.md': '# 测试用例任务\n\n正常、非法参数、权限拒绝、相同键不同参数、重复请求、状态非法迁移、资源不足、失败回滚。\n\n当前最小 Demo 可用统一脚本运行；尚未完成真实数据库/HTTP 集成测试，不能称全链路通过。',
            '04-testing/concurrency-test.md': '# 并发测试任务\n\n多个请求争同一资源、重复业务键、支付取消/完成超时竞争。通过屏障/锁存器控制时序，不用 sleep 猜测。\n\n记录请求数、接受数、完成数、失败分类和最终资源；内存规则通过不代表跨进程幂等。',
            '04-testing/failure-test.md': '# 故障测试任务\n\n逐点注入：写事实前后、提交后通知前、业务生效后 ACK 前、旧 worker 恢复、重建期间迟到请求。\n\nGate：每种失败都能从可恢复事实判定状态、幂等修复、留下审计；未知结果不直接猜失败。',
            '05-review/technical-decisions.md': '# 技术决策记录\n\n当前选择：JDK 21 零依赖内存模型先验证规则，不安装框架，不宣称分布式系统已完成。\n\n后续 ADR 每条记录：问题、选项、决定、证据、代价、失败路径、撤销条件。',
            '05-review/problems-and-solutions.md': '# 问题与解决记录\n\n尚无真实项目故障报告。后续记录：现象、复现、预期、实际、根因、修复、反向测试、遗留边界。\n\n不要将假设中的解决方案或复制的压测数字当实际经历。',
            '05-review/interview-summary.md': '# 项目讲述\n\n按背景 → 不变量 → 时序/所有权 → 失败恢复 → 实际数据 → 取舍 → 未完成部分讲述。\n\n先明确当前仅规则 Demo；没有实测的数据不要写进简历。',
            '06-reports/benchmark-report.md': '# 压测报告\n\n状态：未执行。当前不提供 QPS/P99/吞吐量数字。\n\n待填：机器、OS、JDK、组件配置、数据规模、热点分布、负载模型、预热/持续时间、接受/完成速率、尾延迟、错误分类、资源与 backlog。\n\n对照实验保持业务语义与负载一致；只测库存不足拒绝不能代表成功下单吞吐。',
            '06-reports/retrospective.md': '# 复盘报告\n\n状态：待完整项目实施后填写。\n\n需含：实际交付、失败/根因、数据证据、恢复时间、用户影响、改进、未解决风险与后续任务。',
            'code/README.md': f'# 代码入口\n\n[{demo}.java]({demo}.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。\n\n`java 09-projects/{slug}/code/{demo}.java`\n\n整体检查：`python -B scripts/run_examples.py`。尚无数据库/HTTP/MQ，后续按实施阶段扩展。',
        }
        readme = [f'# {name}', '', f'目标：{phase}。完整系统状态：planned；当前已提供最小规则代码，不冒充项目完成。', '',
                  f'业务范围：{scope}', '', f'架构方向：{architecture}', '', f'## 当前代码\n\n[代码入口](code/README.md)：`{demo}.java`；统一脚本编译运行其断言。', '', '## 项目文档', '']
        readme += [f'- [{path}]({path})' for path in docs if path != 'code/README.md']
        readme += ['', '## Gate', '', '规则 Demo 通过 → 独立编码与边界测试 → 真实持久层/协议 → 并发/故障 → 实际报告。每步需证据；最小代码通过不自动标 completed。']
        put(base / 'README.md', '\n'.join(readme))
        for path, text in docs.items():
            put(base / path, text)
    print(f'Initialized {len(PROJECTS)} project entrypoints; full systems remain planned.')


if __name__ == '__main__':
    main()
