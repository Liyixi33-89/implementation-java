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
| [GenericsDemo](GenericsDemo.java) | java-generics | PECS、上界、擦除后类型相同 |
| [ExceptionsDemo](ExceptionsDemo.java) | java-exceptions | cause 链、try-with-resources、suppressed、关闭顺序 |
| [LambdaDemo](LambdaDemo.java) | java-lambda | Predicate 组合、Function 顺序、捕获约束 |
| [StreamDemo](StreamDemo.java) | java-stream | groupingBy、显式 merge、排序、不可变结果 |
| [OptionalDemo](OptionalDemo.java) | java-optional | orElse 与 orElseGet、map/filter、orElseThrow |
| [OrderingDemo](OrderingDemo.java) | java-ordering | 比较器链、溢出反例、稳定排序、TreeSet 一致性 |
| [LruDemo](LruDemo.java) | java-lru | 访问顺序、淘汰、覆盖、容量校验 |
| [IoDemo](IoDemo.java) | java-io | UTF-8 CSV 流式、空行、文件不存在、坏行 |
| [NioDemo](NioDemo.java) | java-nio | Files/Path、ByteBuffer 状态、FileChannel、Selector、map |
| [ReflectionDemo](ReflectionDemo.java) | java-reflection | 白名单调用、方法不存在、InvocationTargetException |
| [AnnotationDemo](AnnotationDemo.java) | java-annotations | 运行时扫描、Retention、Target、Inherited |
| [ProxyDemo](ProxyDemo.java) | java-proxy | 接口代理、耗时记录、异常透传、Object 方法 |
| [SpiDemo](SpiDemo.java) | java-spi | ServiceLoader providers、缺失配置、ServiceConfigurationError |

需要 JDK 21。单个运行 `java 01-java-core/examples/NumericDemo.java`，全部运行 `python -B scripts/run_examples.py`。

示例中的断言失败会以非零码退出，无需启用 `-ea`。示例通过只说明代码行为，不等于学习者掌握；必须另做独立练习与原理追问，才能更新 [学习进度](../../00-overview/learning-progress.md)。