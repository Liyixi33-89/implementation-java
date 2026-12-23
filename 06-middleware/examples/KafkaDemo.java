import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class KafkaDemo {
    record Cursor(String group, int partition) {}
    record Event(String id, int points) {}
    private final List<List<Event>> log = List.of(
            List.of(new Event("a", 4), new Event("b", 6)), List.of(new Event("c", 7)));
    private final Map<Cursor, Integer> next = new HashMap<>();
    private final Map<String, Map<String, Integer>> ledger = new HashMap<>();

    // 每个分区串行；账本自身是业务结果，offset 故意与账本分开提交。
    boolean consume(Cursor cursor, boolean crashBeforeCommit) {
        int offset = next.getOrDefault(cursor, 0);
        List<Event> records = log.get(cursor.partition());
        if (offset == records.size()) return false;
        Event event = records.get(offset);
        post(cursor.group(), event);
        if (!crashBeforeCommit) next.put(cursor, offset + 1);
        return true;
    }

    void post(String group, Event event) {
        if (event.points() <= 0) throw new IllegalArgumentException("points");
        Integer prior = ledger.computeIfAbsent(group, k -> new HashMap<>())
                .putIfAbsent(event.id(), event.points());
        if (prior != null && prior != event.points()) throw new IllegalStateException("event conflict");
    }

    int total(String group) {
        return ledger.getOrDefault(group, Map.of()).values().stream().mapToInt(Integer::intValue).sum();
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        KafkaDemo demo = new KafkaDemo();
        Cursor points = new Cursor("points", 0);
        Cursor audit = new Cursor("audit", 0);
        check(demo.consume(points, true) && !demo.next.containsKey(points), "commit gap");
        check(demo.consume(points, false) && demo.total("points") == 4, "redelivery without double credit");
        check(demo.next.get(points) == 1 && !demo.next.containsKey(audit), "independent groups");
        check(demo.consume(new Cursor("points", 1), false), "other partition");
        check(demo.consume(points, false) && demo.total("points") == 17, "all entries");
        check(!demo.consume(points, false) && demo.next.get(points) == 2, "end of partition");
        check(demo.consume(audit, false) && demo.total("audit") == 4, "independent replay");
        try {
            demo.post("points", new Event("a", 99));
            throw new AssertionError("changed payload");
        } catch (IllegalStateException expected) {
            check(demo.total("points") == 17, "conflict leaves balance unchanged");
        }
        System.out.println("PASS KafkaDemo: partition offsets, independent groups, crash and replay");
    }
}
