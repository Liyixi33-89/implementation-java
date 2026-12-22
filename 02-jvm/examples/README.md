# JVM / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [JvmMemoryDemo](JvmMemoryDemo.java) | jvm-memory | 栈隔离、StackOverflowError、堆共享、Class 元数据、直接内存 |
| [GcDemo](GcDemo.java) | jvm-gc | GC Roots 可达性、循环引用、年龄晋升、Minor GC |
| [ClassLoadingDemo](ClassLoadingDemo.java) | jvm-loading | 类加载器层级、双亲委派、隔离、ClassNotFoundException |
| [JvmTuningDemo](JvmTuningDemo.java) | jvm-tuning | GC 日志分析、泄漏/停顿/频率诊断、堆容量 |
| [JvmOomDemo](JvmOomDemo.java) | jvm-oom | OOM 分类、泄漏候选、引用链、排查清单 |

JDK 21，直接运行 `java 02-jvm/examples/GcDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例不制造真实 OOM。