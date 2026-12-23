import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public final class RabbitMqDemo {
    record Message(String eventId, String body) {}
    record Receipt(boolean confirmed, boolean returned) {}
    private final Map<String, Set<Deque<Message>>> routes = new HashMap<>();

    // direct exchange，mandatory=true；用队列名去重，避免按队列内容比较。
    private final Map<String, Set<String>> bindings = new HashMap<>();
    private final Map<String, Deque<Message>> queues = new HashMap<>();

    void bind(String key, String name) {
        bindings.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(name);
        queues.computeIfAbsent(name, k -> new ArrayDeque<>());
    }

    Receipt publish(String key, Message message) {
        Set<String> targets = bindings.getOrDefault(key, Set.of());
        for (String queue : targets) queues.get(queue).addLast(message);
        return new Receipt(true, targets.isEmpty());
    }

    // 每个通道只允许一条未确认消息；delivery tag 不是业务键。
    static final class Channel {
        final Deque<Message> ready;
        Message inFlight;
        long tag;
        Channel(Deque<Message> ready) { this.ready = ready; }
        Message take() {
            if (inFlight != null || ready.isEmpty()) return null;
            tag++;
            return inFlight = ready.removeFirst();
        }
        void ack(long deliveryTag) {
            if (inFlight == null || tag != deliveryTag) throw new IllegalStateException("unknown delivery");
            inFlight = null;
        }
        void close() {
            if (inFlight != null) ready.addFirst(inFlight);
            inFlight = null;
        }
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        var broker = new RabbitMqDemo();
        var event = new Message("evt-7", "order-7");
        broker.bind("paid", "invoice");
        broker.bind("paid", "audit");
        check(broker.publish("missing", event).equals(new Receipt(true, true)), "return despite confirm");
        check(broker.publish("paid", event).equals(new Receipt(true, false)), "routed");
        var first = new Channel(broker.queues.get("invoice"));
        broker.publish("paid", new Message("evt-8", "order-8"));
        Map<String, String> invoices = new HashMap<>();
        Message m = first.take();
        invoices.put(m.eventId(), m.body());
        check(first.take() == null && first.ready.size() == 1, "prefetch bound");
        first.close();
        var second = new Channel(first.ready);
        Message retry = second.take();
        check(retry.equals(event) && retry.body().equals(invoices.putIfAbsent(retry.eventId(), retry.body())),
                "verify business result before ack");
        second.ack(second.tag);
        check(invoices.size() == 1 && second.ready.size() == 1, "one invoice");
        check(broker.queues.get("audit").size() == 2, "independent queue");
        try {
            second.ack(second.tag);
            throw new AssertionError("duplicate ack");
        } catch (IllegalStateException expected) {
            check(second.ready.size() == 1, "no extra removal");
        }
        System.out.println("PASS RabbitMqDemo: direct routing, return, prefetch, ack and requeue");
    }
}
