# 中间件 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [RocketMqDemo](RocketMqDemo.java) | mq-rocketmq | 发送失败、重试、死信、重复 msgId 幂等、顺序键、延迟消息、版本号 |
| [NginxDemo](NginxDemo.java) | middleware-nginx | location 匹配、XFF 追加、上游健康、全部不可用、limit_req、安全头 |
| [KafkaDemo](KafkaDemo.java) | mq-kafka | 分区偏移量、独立消费组、提交前故障重放与幂等收敛 |
| [RabbitMqDemo](RabbitMqDemo.java) | mq-rabbitmq | Direct 路由、Return 退回、prefetch、断线重入队幂等 ack |
| [ElasticsearchDemo](ElasticsearchDemo.java) | middleware-es | 倒排索引、TF-IDF 排序、keyword/范围过滤、删除与窗口校验 |

JDK 21，直接运行 `java 06-middleware/examples/RocketMqDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例是语义模拟，未连接真实 Broker。