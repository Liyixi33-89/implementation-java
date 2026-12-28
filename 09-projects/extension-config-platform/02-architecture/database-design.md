# 数据库设计

状态：当前为**本地事务替身**（`ConfigStore` 内存 + Append-Only WAL，单进程锁串行）；**真实 MySQL 表结构与并发 CAS 校验为 planned**。

## 当前 WAL 模型（已实现）

- 文件：`CREATE` / `PUBLISH` 两类记录，字段以 `b64:` 前缀 base64 编码（含制表符/换行/中文原样还原）。
- 写入：循环写完整 `ByteBuffer`（部分写入检测，写 0 抛错）；`force(false)` 落盘。
- 恢复：启动时截断最后一条不完整行（`truncatedOnLoad` 标志），重放恢复**配置值 + 历史版本 + 审计**（`AuditEntry` 重建）。
- 一致性：先写 WAL 成功、再改内存/审计（WAL 失败内存不变）。

## 真实 MySQL 设计（planned）

若后续接入真实 MySQL，需要：
- `config_item(key PK, type, current_version, current_value, version)` 唯一键/版本列；
- `config_version(key, version, value, operator, comment, at_ms, PK(key, version))` 历史只增不删；
- `config_audit(audit_id PK, key, from_version, to_version, operator, action, comment, at_ms)`；
- 并发 CAS：`UPDATE config_item SET current_version=?, current_value=?, version=version+1 WHERE key=? AND current_version=?`（影响 0 行 → 版本冲突 409）；
- 用真实数据库验证唯一键竞争、事务回滚、锁等待，不以 H2 替代 MySQL 并发语义。
