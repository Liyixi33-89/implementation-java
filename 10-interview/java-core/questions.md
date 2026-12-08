# Java 基础追问（配合实际代码验收）

| 问题 | 合格要点 | 动手验证 |
| --- | --- | --- |
| 为什么 equals/hashCode 一起重写？ | 相等对象同 hash，同 hash 不必相等 | 用不可变键与冲突值测试 |
| 可变键有什么问题？ | 插入后哈希改变，查询路径不一致 | EqualityDemo 并独立解释 |
| ArrayList 与 LinkedList 如何选？ | 数组访问/移位、链表定位、真实负载 | 不凭微基准一句话选型 |
| remove(1) 与 remove(Integer.valueOf(1))？ | 索引与值重载 | CollectionsDemo |
| 泛型 extends/super 如何选？ | producer extends、consumer super | 实现 copy 并编译 |
| double 为什么不适合金额？ | 二进制近似、舍入与币种政策 | NumericDemo |
| try-with-resources 解决什么？ | 自动关闭、异常链与 suppressed | 关闭失败反例 |
| Stream 的重复 key 怎么处理？ | merge 策略必须显式 | 用户金额聚合 |
| JDK 代理的限制？ | 接口、异常透传、Object 方法 | 独立接口代理 |
| Optional 是否到处都用？ | 返回可选值，不滥用字段/参数 | orElseGet 懒执行 |

不靠背答案打勾；至少一个独立练习 + 一个异常追问达标。
