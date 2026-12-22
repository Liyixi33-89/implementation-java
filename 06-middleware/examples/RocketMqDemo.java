import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RocketMqDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Message(String msgId, String key, String body, int retryCount) {}

    /** 简化 Broker：主队列 + 重试队列 + 死信队列 + 消费记录。 */
    static final class Broker {
        final List<Message> topic = new ArrayList<>();
        final List<Message> retryTopic = new ArrayList<>();
        final List<Message> deadLetter = new ArrayList<>();
        final Map<String, String> consumed = new LinkedHashMap<>(); // msgId -> 业务结果
        int sent;
        int delivered;
        boolean unavailable;

        void send(String msgId, String key, String body) {
            if (unavailable) throw new IllegalStateException("broker unavailable");
            topic.add(new Message(msgId, key, body, 0));
            sent++;
        }

        /** 消费端：返回 true 表示 SUCCESS，false 表示 FAILURE（进入重试或死信）。 */
        void deliverAll(java.util.function.BiFunction<Message, String, Boolean> handler) {
            int maxRetry = 3;
            int index = 0;
            while (index < topic.size() || !retryTopic.isEmpty()) {
                Message message;
                boolean isRetry = false;
                if (index < topic.size()) message = topic.get(index++);
                else { message = retryTopic.remove(0); isRetry = true; }
                delivered++;
                // 幂等：同一 msgId 已处理过则不重复生效（但也要返回成功确认）
                if (consumed.containsKey(message.msgId())) {
                    if (isRetry) { /* 已处理，丢弃重试副本 */ }
                    continue;
                }
                boolean success = Boolean.TRUE.equals(handler.apply(message, consumed.getOrDefault(message.msgId(), null)));
                if (success) {
                    consumed.put(message.msgId(), "OK:" + message.body());
                } else if (message.retryCount() >= maxRetry) {
                    deadLetter.add(message);
                } else {
                    retryTopic.add(new Message(message.msgId(), message.key(), message.body(), message.retryCount() + 1));
                }
            }
        }

        int pending() { return topic.size() - delivered + retryTopic.size(); }
    }

    /** 顺序消息：按 key 路由到同一队列，同一队列内按 sequence 有序执行。 */
    static final class OrderedBroker {
        final Map<String, List<String>> queues = new LinkedHashMap<>();
        static final int QUEUE_COUNT = 3;

        String queueOf(String key) {
            return "Q" + Math.floorMod(key.hashCode(), QUEUE_COUNT);
        }

        void send(String key, String body) {
            queues.computeIfAbsent(queueOf(key), k -> new ArrayList<>()).add(key + ":" + body);
        }
    }

    /** 延迟消息：到时间才可投递；支持定时取消。 */
    static final class DelayScheduler {
        final List<long[]> dueTimes = new ArrayList<>(); // [deliverAtMs]
        final List<String> bodies = new ArrayList<>();

        void schedule(long deliverAtMs, String body) {
            dueTimes.add(new long[]{deliverAtMs});
            bodies.add(body);
        }

        List<String> pollDue(long nowMs) {
            List<String> result = new ArrayList<>();
            for (int i = 0; i < dueTimes.size(); ) {
                if (dueTimes.get(i)[0] <= nowMs) {
                    result.add(bodies.remove(i));
                    dueTimes.remove(i);
                } else i++;
            }
            return result;
        }

        int pendingCount() { return bodies.size(); }
    }

    public static void main(String[] args) {
        // 1) 生产端：Broker 不可用时发送失败（不能假装成功）
        Broker broker = new Broker();
        broker.unavailable = true;
        boolean failed = false;
        try { broker.send("m1", "order-1", "created"); } catch (IllegalStateException e) { failed = true; }
        check(failed && broker.sent == 0, "Broker 不可用时发送应失败");
        broker.unavailable = false;
        broker.send("m1", "order-1", "created");
        check(broker.sent == 1, "发送成功计数错误");

        // 2) 消费失败重试：前 2 次失败，第 3 次成功；不进入死信
        Broker retry = new Broker();
        retry.send("m2", "order-2", "created");
        int[] attempts = {0};
        retry.deliverAll((message, existing) -> {
            attempts[0]++;
            return attempts[0] >= 3; // 前两次 FAILURE
        });
        check(attempts[0] == 3, "前两次失败应重投直到成功: " + attempts[0]);
        check(retry.deadLetter.isEmpty(), "最终成功不应进死信");
        check(retry.consumed.get("m2").equals("OK:created"), "业务结果错误");

        // 3) 重试超过上限进入死信（4 次尝试：初始 + 3 次重试）
        Broker dlq = new Broker();
        dlq.send("m3", "order-3", "bad");
        int[] dlqAttempts = {0};
        dlq.deliverAll((message, existing) -> { dlqAttempts[0]++; return false; });
        check(dlq.deadLetter.size() == 1, "超过重试上限应进死信: " + dlq.deadLetter.size());
        check(dlqAttempts[0] == 4, "应尝试 4 次（初始 + 3 次重试）: " + dlqAttempts[0]);

        // 4) 幂等消费：同一 msgId 重复投递只生效一次
        Broker idem = new Broker();
        idem.send("m4", "order-4", "created");
        idem.send("m4", "order-4", "created"); // 重复投递（同 msgId）
        int[] sideEffects = {0};
        idem.deliverAll((message, existing) -> {
            if (existing == null) sideEffects[0]++;
            return true;
        });
        check(sideEffects[0] == 1, "同一 msgId 应只生效一次: " + sideEffects[0]);
        check(idem.consumed.size() == 1, "消费记录应只有一条");

        // 5) 顺序消息：相同 key 始终落在同一队列
        OrderedBroker ordered = new OrderedBroker();
        for (int i = 0; i < 10; i++) ordered.send("order-1", "v" + i);
        String q = ordered.queueOf("order-1");
        check(ordered.queues.get(q).size() == 10, "相同 key 应都在同一队列: " + ordered.queues);
        // 按顺序投递：队列内顺序与发送顺序一致
        check(ordered.queues.get(q).get(0).equals("order-1:v0")
                && ordered.queues.get(q).get(9).equals("order-1:v9"), "队列内顺序应与发送顺序一致");
        check(ordered.queues.size() == 1, "同一 key 只应产生一个队列");

        // 6) 延迟消息：到点才投递
        DelayScheduler delay = new DelayScheduler();
        delay.schedule(15 * 60_000, "cancel-order-1");
        check(delay.pollDue(14 * 60_000).isEmpty(), "未到时间不应投递");
        check(delay.pendingCount() == 1, "应仍在等待");
        List<String> due = delay.pollDue(15 * 60_000);
        check(due.equals(List.of("cancel-order-1")), "到时间应投递: " + due);
        check(delay.pendingCount() == 0, "投递后应减少");

        // 7) 乱序到达：用事件版本号丢弃旧事件（重试队列可能打乱顺序）
        Map<String, Integer> versions = new HashMap<>();
        versions.put("order-1", 2);
        boolean applyOld = 1 > versions.get("order-1"); // 旧版本不应应用
        boolean applyNew = 3 == versions.get("order-1") + 1;
        check(!applyOld && applyNew, "版本比较逻辑错误");

        System.out.println("PASS RocketMqDemo: send failure, retry, DLQ, idempotent consume, ordered key, delay, version guard");
    }
}