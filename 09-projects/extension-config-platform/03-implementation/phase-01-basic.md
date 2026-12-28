# 基础切片：配置版本模型与类型校验

已交付（零依赖，JDK 21）：`cfg.ConfigModels` + `cfg.ConfigVersionDemo`。

## 交付内容

- `ConfigType`（STRING/INT/BOOL/JSON）与 `ConfigValue` 类型校验：INT 必须可解析为 long；BOOL 仅 `true`/`false`；**JSON 做严格语法校验**（递归下降，拒绝 `{invalid}`、尾逗号、未闭合字符串等）。
- `ConfigEntry`（key/type/initialValue/currentVersion/currentValue/history）+ `snapshot()` 防御性拷贝（改快照不影响存储）。
- 异常类型：`ConfigNotFoundException` / `VersionConflictException(expected, actual)` / `ValidationException`。

## Gate（已通过）

- 合法/非法类型都有行为断言；非法值不写 WAL、不改版本。
- `ConfigVersionDemo` 通过：版本冲突与回滚生成新版本。

## 下一步

`phase-02-config-version.md`：版本化发布、乐观锁、回滚、审计。
