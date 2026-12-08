# 生成示例

## 用途

为一个主题产出可编译、可断言、可登记的最小 JDK 21 示例。

## 输入

主题 ID、要证明的机制（一句）、允许的依赖范围（默认零依赖）、时间上限。

## 硬性要求

遵循 `.ai/rules/code-style.md` 第二节：

- `public final class XxxDemo` + `main`
- 自带 `check(boolean, String)`，失败抛 `AssertionError`
- 成功打印 `PASS XxxDemo: <覆盖点>`
- 不用 `sleep` 造时序；并发用锁存器 + 超时
- 资源在 `finally` 关闭
- 不超过约 120 行；超过说明要拆成两个示例

## 步骤

1. 先写"这个示例证明什么"和"它不证明什么"两句话。
2. 写 3-5 条断言，覆盖正常 + 至少一条反例/边界。
3. 实现，`javac --release 21 -encoding UTF-8` 编译。
4. 实际运行，把输出贴进报告；失败就改，不改断言。
5. 在 `scripts/examples.json` 登记 `path`、`main`、`topic`。
6. 跑 `python -B scripts/run_examples.py` 确认纳入门禁。
7. 正文第 6 节写路径、命令、预期输出、验证状态。

## 输出

```
示例文件 → 断言覆盖点 → 实际运行输出 → 不证明什么 → 登记结果
```

## 禁止

- 未实际运行就标 `verification: verified`。
- 用随机数或时间做不断言的输出。
- 依赖本机路径、私有端口、外部服务。
- 为"看起来高级"引入框架。