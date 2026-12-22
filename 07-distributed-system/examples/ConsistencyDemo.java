import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ConsistencyDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record OutboxEvent(String eventId, String aggregateId, String type, String payload,
                       String status, String owner, long leaseUntil) {}

    /** 模拟 outbox_event 表 + 业务表：业务写入与事件写入在同一事务里一起提交。 */
    static final class Outbox {
        final Map<String, String> orderTable = new LinkedHashMap<>();
        final List<OutboxEvent> events = new ArrayList<>();
        final List<String> published = new ArrayList<>();

        /** 本地事务：写业务 + 写 Outbox 事件（一起成功或一起回滚）。 */
        void placeOrder(String orderNo, String payload) {
            orderTable.put(orderNo, payload);
            events.add(new OutboxEvent("evt-" + orderNo, orderNo, "ORDER_CREATED", payload,
                    "PENDING", null, 0));
        }

        /** 短事务 claim：条件更新 + 租约，返回被 claim 的事件（模拟 FOR UPDATE SKIP LOCKED）。 */
        List<OutboxEvent> claim(String owner, long now, int batch) {
            List<OutboxEvent> claimed = new ArrayList<>();
            for (int i = 0; i < events.size() && claimed.size() < batch; i++) {
                OutboxEvent event = events.get(i);
                boolean claimable = "PENDING".equals(event.status())
                        || ("CLAIMED".equals(event.status()) && event.leaseUntil() < now);
                if (!claimable) continue;
                OutboxEvent updated = new OutboxEvent(event.eventId(), event.aggregateId(), event.type(),
                        event.payload(), "CLAIMED", owner, now + 30);
                events.set(i, updated);
                claimed.add(updated);
            }
            return claimed;
        }

        /** 发送后短事务确认：必须带 owner 条件，过期 worker 不能误标。 */
        boolean confirm(String eventId, String owner, String payload) {
            for (int i = 0; i < events.size(); i++) {
                OutboxEvent event = events.get(i);
                if (!event.eventId().equals(eventId)) continue;
                if (!"CLAIMED".equals(event.status()) || !owner.equals(event.owner())) return false;
                events.set(i, new OutboxEvent(event.eventId(), event.aggregateId(), event.type(), event.payload(),
                        "PUBLISHED", owner, event.leaseUntil()));
                published.add(payload);
                return true;
            }
            return false;
        }
    }

    /** 投递是至少一次：发送成功但确认前宕机会重复投递；消费端按 eventId 幂等。 */
    static final class Consumer {
        final Map<String, String> processed = new LinkedHashMap<>();
        int duplicateIgnored;

        boolean handle(OutboxEvent event) {
            if (processed.containsKey(event.eventId())) {
                duplicateIgnored++;
                return true; // 已处理，返回成功确认
            }
            processed.put(event.eventId(), event.payload());
            return true;
        }
    }

    /** 对账：比较业务表与事件/下游状态，找出缺失。 */
    static List<String> reconcile(Map<String, String> orders, List<OutboxEvent> events,
                                  Consumer consumer) {
        List<String> diffs = new ArrayList<>();
        for (String orderNo : orders.keySet()) {
            boolean hasEvent = events.stream().anyMatch(e -> e.aggregateId().equals(orderNo));
            if (!hasEvent) diffs.add("MISSING_OUTBOX:" + orderNo);
            else {
                OutboxEvent event = events.stream().filter(e -> e.aggregateId().equals(orderNo)).findFirst().orElseThrow();
                if (!consumer.processed.containsKey(event.eventId())) diffs.add("NOT_CONSUMED:" + orderNo);
            }
        }
        return diffs;
    }

    public static void main(String[] args) {
        // 1) 业务与 Outbox 同事务：有订单必有事件
        Outbox outbox = new Outbox();
        outbox.placeOrder("O1", "book:2");
        check(outbox.orderTable.size() == 1 && outbox.events.size() == 1, "业务与事件应同时存在");
        check(outbox.events.get(0).status().equals("PENDING"), "初始状态应为 PENDING");

        // 2) 短事务 claim：拿一批，状态变 CLAIMED，带租约
        List<OutboxEvent> claimed = outbox.claim("worker-1", 0, 10);
        check(claimed.size() == 1 && claimed.get(0).status().equals("CLAIMED"), "claim 失败");
        check(claimed.get(0).owner().equals("worker-1"), "owner 应记录");
        // 租约内其它 worker 不能重复 claim
        check(outbox.claim("worker-2", 10, 10).isEmpty(), "租约内不应被再次 claim");

        // 3) 确认发布：带 owner 条件；错误 owner 不能确认
        check(!outbox.confirm("evt-O1", "worker-2", "book:2"), "错误 owner 不应能确认");
        check(outbox.confirm("evt-O1", "worker-1", "book:2"), "正确 owner 应能确认");
        check(outbox.events.get(0).status().equals("PUBLISHED"), "确认后应为 PUBLISHED");
        check(outbox.published.equals(List.of("book:2")), "发布记录错误");

        // 4) 至少一次：发送成功但确认前宕机 → 租约过期后被再次 claim，重复投递
        Outbox crash = new Outbox();
        crash.placeOrder("O2", "pen:1");
        List<OutboxEvent> firstClaim = crash.claim("worker-1", 0, 10);
        check(firstClaim.size() == 1, "第一次 claim");
        // 发送成功但没确认（模拟宕机）：租约 30 后过期，worker-2 重新 claim
        List<OutboxEvent> secondClaim = crash.claim("worker-2", 31, 10);
        check(secondClaim.size() == 1 && secondClaim.get(0).owner().equals("worker-2"),
                "租约过期后应可被重新 claim: " + secondClaim);
        // 旧 worker 此时再确认会被 owner 条件拒绝
        check(!crash.confirm("evt-O2", "worker-1", "pen:1"), "过期 worker 确认应失败");
        check(crash.confirm("evt-O2", "worker-2", "pen:1"), "新 owner 应能确认");

        // 5) 消费端幂等：同一 eventId 投递两次只处理一次
        Consumer consumer = new Consumer();
        OutboxEvent evt = new OutboxEvent("evt-O1", "O1", "ORDER_CREATED", "book:2",
                "PUBLISHED", "worker-1", 0);
        consumer.handle(evt);
        consumer.handle(evt); // 重复投递
        check(consumer.processed.size() == 1 && consumer.duplicateIgnored == 1,
                "重复投递应被幂等忽略");

        // 6) 对账：找出未消费的事件
        Map<String, String> orders = new LinkedHashMap<>();
        orders.put("O1", "book:2");
        orders.put("O9", "ghost"); // 没有事件
        List<String> diffs = reconcile(orders, outbox.events, consumer);
        check(diffs.contains("MISSING_OUTBOX:O9"), "应发现缺 Outbox 事件: " + diffs);
        check(!diffs.contains("NOT_CONSUMED:O1"), "已消费不应报差异");

        // 7) 补偿：超时未消费的重试（重新投递未处理事件）
        Map<String, String> orders2 = new LinkedHashMap<>(Map.of("O1", "book:2"));
        Consumer empty = new Consumer();
        check(reconcile(orders2, outbox.events, empty).contains("NOT_CONSUMED:O1"),
                "未消费应被发现");
        empty.handle(outbox.events.get(0)); // 补偿重投
        check(reconcile(orders2, outbox.events, empty).isEmpty(), "补偿后应无差异");

        // 8) 失败事件告警：状态 FAILED 需人工
        Outbox failed = new Outbox();
        failed.placeOrder("O3", "x");
        failed.events.set(0, new OutboxEvent("evt-O3", "O3", "ORDER_CREATED", "x",
                "FAILED", "worker-1", 0));
        check(failed.claim("worker-2", 100, 10).isEmpty(), "FAILED 事件不应自动重新 claim");

        System.out.println("PASS ConsistencyDemo: outbox same-tx, claim lease, owner confirm, at-least-once, consumer idempotency, reconcile");
    }
}