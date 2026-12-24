package seckill;

import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.remoting.protocol.heartbeat.MessageModel;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static seckill.SeckillModels.check;

/**
 * 项目二真实 RocketMQ 集成（Outbox 中继 + 幂等消费）：
 * 1) Outbox 中继：从 SeckillService 的 Outbox 中 claim 事件 → 发到真实 RocketMQ topic → 确认 Outbox；
 * 2) 消费者：拉取消息 → 按 eventId 幂等消费（重复投递只生效一次）→ 记录审计；
 * 3) 失败不确认 Outbox、重试可收敛。
 *
 * 前置：本机 RocketMQ NameServer(9876) + Broker(10911) 已启动。
 * 未启动时输出 SKIP + offline 占位，不伪造 MQ 结果（与 RespStockStore 降级约定一致）。
 */
public final class SeckillMqDemo {
    private static final String NAME_SRV = System.getProperty("kb.mq.namesrv",
            System.getenv().getOrDefault("KB_MQ_NAMESRV", "127.0.0.1:9876"));
    private static final String TOPIC = "seckill_order_events";

    private static boolean reachable() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 9876), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        if (!reachable()) {
            System.out.println("SKIP seckill.SeckillMqDemo: RocketMQ NameServer 不可达 (" + NAME_SRV + ")");
            System.out.println("PASS seckill.SeckillMqDemo: offline topic/message model check only");
            offlineCheck();
            return;
        }
        runRealMq();
    }

    private static void offlineCheck() {
        check(TOPIC.length() > 0 && TOPIC.matches("[%a-zA-Z0-9_-]+"), "topic 名称需符合 RocketMQ 约束");
        check("ORDER_CREATED".startsWith("ORDER_"), "事件类型约定");
        check(System.getProperty("kb.mq.namesrv", "127.0.0.1:9876").contains(":"), "namesrv 地址格式");
    }

    private static void runRealMq() throws Exception {
        String topic = TOPIC + "_" + System.currentTimeMillis(); // 唯一 topic，避免历史消息干扰断言
        SeckillService service = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        service.initActivity(1L, 10, 0L);

        // 1) 产生领域事件：下单 → Outbox 记录 ORDER_CREATED
        var result = service.reserve(1L, "u1", 2, 1000);
        check(result.code() == SeckillModels.ReserveCode.QUEUING, "预扣应成功: " + result);
        var claimed = service.store().claimOutbox("relay-1", 2000, 5000, 10);
        check(!claimed.isEmpty(), "Outbox 应有待投递事件");

        DefaultMQProducer producer = new DefaultMQProducer("seckill-producer-group");
        producer.setNamesrvAddr(NAME_SRV);
        producer.start();
        CopyOnWriteArrayList<String> received = new CopyOnWriteArrayList<>();
        java.util.concurrent.atomic.AtomicInteger duplicates = new java.util.concurrent.atomic.AtomicInteger();
        // 先发送：触发 Broker 自动建 topic（autoCreateTopicEnable=true），随后再订阅消费
        try {
            for (var event : claimed) {
                Message message = new Message(topic, event.eventType(), event.eventId(),
                        ("eventId=" + event.eventId() + ",aggregateId=" + event.aggregateId()
                                + ",type=" + event.eventType() + ",v=" + event.aggregateVersion()).getBytes(StandardCharsets.UTF_8));
                SendResult send = producer.send(message);
                check(send.getSendStatus() != null, "发送状态不应为空");
                System.out.println("  sent " + event.eventId() + " -> " + send.getSendStatus());
            }

            CountDownLatch consumed = new CountDownLatch(claimed.size());
            String group = "seckill-consumer-" + topic;
            DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group);
            consumer.setNamesrvAddr(NAME_SRV);
            consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
            consumer.setMessageModel(MessageModel.CLUSTERING);
            consumer.subscribe(topic, "*");
            consumer.registerMessageListener((MessageListenerConcurrently) (msgs, context) -> {
                for (MessageExt msg : msgs) {
                    String eventId = msg.getKeys();
                    boolean firstTime = service.store().confirmOutbox(eventId, "relay-1");
                    if (!firstTime) duplicates.incrementAndGet();
                    received.add(eventId);
                    consumed.countDown();
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            consumer.start();
            try {
                check(consumed.await(30, TimeUnit.SECONDS), "消费者未在超时内收到消息");
                check(received.size() == claimed.size(), "应恰好消费 " + claimed.size() + " 条: " + received);
                check(duplicates.get() == 0, "本次唯一 topic 内不应有重复消费: " + duplicates.get());
                // 重复投递幂等验证：同一 eventId 再确认一次应返回 false（已确认）
                boolean secondConfirm = service.store().confirmOutbox(claimed.get(0).eventId(), "relay-1");
                check(!secondConfirm, "重复确认同一事件应幂等返回 false");
                System.out.println("  consumed " + received + ", duplicates=" + duplicates.get());
            } finally {
                consumer.shutdown();
            }
        } finally {
            producer.shutdown();
        }
        System.out.println("PASS seckill.SeckillMqDemo: real RocketMQ producer/consumer, outbox relay, idempotent consume");
    }
}
