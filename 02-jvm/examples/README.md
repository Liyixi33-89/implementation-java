# JVM / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [JvmMemoryDemo](JvmMemoryDemo.java) | jvm-memory | 栈隔离、StackOverflowError、堆共享、Class 元数据、直接内存 |
| [GcDemo](GcDemo.java) | jvm-gc | GC Roots 可达性、循环引用、年龄晋升、Minor GC |

JDK 21，直接运行 `java 02-jvm/examples/GcDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例不制造真实 OOM。