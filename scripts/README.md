# 知识库工具

- `python -B scripts/validate_kb.py`：离线校验 ID、前置、十二节、索引、链接、状态与证据。
- `python -B scripts/run_examples.py`：JDK 21 编译运行全部登记示例，临时产物自动清理。
- `python -B scripts/test_validate_kb.py`：门禁反向测试，违规样本必须失败；临时仓库副本自动清理。
- `python -B scripts/initialize_kb.py`：仅创建缺失导航/清单，不覆盖已有文件；新增主题仍需按贡献规范更新。
- `python -B scripts/initialize_projects.py`：创建缺失项目入口，不冒充完整实现。
- `python -B scripts/initialize_resources.py`：创建缺失资料/面试入口。

初始化工具是维护辅助，不用反复运行代替内容评审。校验不能证明语义正确或学习者已经掌握。
