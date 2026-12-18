# Java 基础 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [NumericDemo](NumericDemo.java) | java-types | 小数、scale、舍入、溢出 |
| [ControlFlowDemo](ControlFlowDemo.java) | java-control | 守卫条件、switch 表达式、循环终止、越界拒绝 |
| [StringDemo](StringDemo.java) | java-strings | 不可变、equals 与 ==、split limit、脱敏 |
| [OopDemo](OopDemo.java) | java-oop | 接口隔离、多态替换、模板方法 |
| [EqualityDemo](EqualityDemo.java) | java-equality | 去重、可变键、哈希冲突 |
| [RecordDemo](RecordDemo.java) | java-records | 紧凑构造器、防御性拷贝、浅不可变反例 |
| [CollectionsDemo](CollectionsDemo.java) | java-list | 安全遍历、删除重载、防御性拷贝 |
| [MapDemo](MapDemo.java) | java-map | merge、putIfAbsent、null 语义、不可变视图 |
| [HashMapDemo](HashMapDemo.java) | java-hashmap | 扰动、桶寻址、tableSizeFor、阈值 |

需要 JDK 21。单个运行 `java 01-java-core/examples/NumericDemo.java`，全部运行 `python -B scripts/run_examples.py`。

示例中的断言失败会以非零码退出，无需启用 `-ea`。示例通过只说明代码行为，不等于学习者掌握；必须另做独立练习与原理追问，才能更新 [学习进度](../../00-overview/learning-progress.md)。