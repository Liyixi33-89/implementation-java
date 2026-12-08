# 代码规则

## 一、基线

- JDK 21，`javac --release 21 -encoding UTF-8`。
- 默认零第三方依赖；要引入必须先获得确认，并说明它能证明什么、替换代价是什么。
- 源文件用 LF，UTF-8 无 BOM（由 `.gitattributes` 与 `.gitignore` 保障）。

## 二、示例形态（所有 `examples/` 与项目 `code/` 统一）

一个示例必须同时满足：

1. `public final class XxxDemo`，含 `main`，不依赖测试框架。
2. 自带 `check(boolean, String)` 断言，失败抛 `AssertionError` 并带可读信息（因此无需 `-ea`）。
3. 成功时最后打印一行 `PASS <类名>: <覆盖点>`，供 `run_examples.py` 校验。
4. 不依赖 `Thread.sleep` 制造时序；并发用 `CountDownLatch`/`CyclicBarrier`/锁存器，并设等待超时。
5. 所有等待都有上限（建议 ≤5s），所有线程池/流在 `finally` 中关闭。
6. 不写真实密钥、不写真实用户数据、不做无边界压测、不制造无限循环或大内存分配。
7. 在 `scripts/examples.json` 登记，且 `topic` 或 `project` 至少填一个。

## 三、命名与结构

- 类名体现职责，禁止 `Test1`、`Demo2`。
- 领域代码区分：`controller` 只做协议转换，`application` 管用例与事务，`domain` 纯业务规则，`infrastructure` 管外部依赖。
- 异常：业务失败用非受检异常 + 错误码；不吞异常；包装必须带 cause。

## 四、并发与分布式红线

- 说明中间态、幂等键、超时未知结果、补偿与恢复责任，缺一项不算完成。
- 不把 `DuplicateKeyException` 一律当成功；先核对幂等键、请求内容与既有结果。
- Outbox 是至少一次投递，消费端必须事务性幂等。
- 条件更新必须判定影响行数；不能用"先查后改"代替。

## 五、测试

- 每个核心规则至少覆盖：正常、非法输入、重复执行、资源不足/超限。
- 测试名描述行为，不写 `test1`。
- 未运行的测试不得写成通过；覆盖率数字必须有实际报告。

## 六、提交

- 一个提交聚焦一类变化；提交信息写清"改了什么 + 怎么验证的"。
- 不提交 `*.class`、`*.hprof`、`target/`、`__pycache__/`、`.session_tmps/`。