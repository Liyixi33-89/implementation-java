import java.util.LinkedHashMap;
import java.util.Map;

/** 单源、串行应用，序号仅表示本实验的连续提交前缀。 */
public final class ReplicationDemo {
    record Change(String sku, int available) {}
    record Read(String node, Integer available) {}
    private final Map<String, Change> binlog = new LinkedHashMap<>();
    private final Map<String, Integer> source = new LinkedHashMap<>();
    private final Map<String, Integer> replica = new LinkedHashMap<>();
    private int received, applied;

    int commit(String requestId, Change change) {
        if (requestId.isBlank() || change.available() < 0) throw new IllegalArgumentException();
        Change old = binlog.putIfAbsent(requestId, change);
        if (old != null && !old.equals(change)) throw new IllegalStateException("request conflict");
        if (old == null) source.put(change.sku(), change.available());
        return java.util.List.copyOf(binlog.keySet()).indexOf(requestId) + 1;
    }

    void receive() { received = binlog.size(); }

    boolean applyNext() {
        if (applied == received) return false;
        Change next = java.util.List.copyOf(binlog.values()).get(applied);
        replica.put(next.sku(), next.available());
        applied++;
        return true;
    }

    Read read(String sku, int required) {
        if (required < 0 || required > binlog.size()) throw new IllegalArgumentException("unknown position");
        return applied >= required ? new Read("replica", replica.get(sku))
                                   : new Read("source", source.get(sku));
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        var db = new ReplicationDemo();
        db.commit("seed", new Change("book", 5));
        db.receive();
        check(db.applyNext(), "initial copy");
        int position = db.commit("order-1", new Change("book", 3));
        db.receive();
        check(db.received == 2 && db.applied == 1, "receipt is not visibility");
        check(db.read("book", 0).equals(new Read("replica", 5)), "stale read");
        check(db.read("book", position).equals(new Read("source", 3)), "read your writes");
        check(db.applyNext() && !db.applyNext(), "stop at relay end");
        check(db.read("book", position).equals(new Read("replica", 3)), "caught up");
        db.commit("order-2", new Change("book", 1));
        check(db.commit("order-1", new Change("book", 3)) == position, "replay original token");
        try {
            db.commit("order-1", new Change("book", 4));
            throw new AssertionError("conflicting retry");
        } catch (IllegalStateException expected) {
            check(db.read("book", 3).available() == 1, "no rollback by replay");
        }
        System.out.println("PASS ReplicationDemo: relay lag, read fence, replay and conflict");
    }
}
