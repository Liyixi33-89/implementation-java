import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RedisPersistenceDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Command(String op, String key, String value) {}

    enum Fsync { ALWAYS, EVERYSEC, NO }

    /** AOF：file 表示已刷盘命令；buffer 表示内存缓冲中、崩溃会丢失的命令。 */
    static final class Aof {
        final Fsync policy;
        final List<Command> file = new ArrayList<>();
        final List<Command> buffer = new ArrayList<>();

        Aof(Fsync policy) { this.policy = policy; }

        void append(Command command) {
            buffer.add(command);
            if (policy == Fsync.ALWAYS) flush();
        }

        void flush() {
            file.addAll(buffer);
            buffer.clear();
        }

        /** AOF 重写：把大量历史命令压缩成当前状态的最小命令集。 */
        void rewrite(Store state) {
            file.clear();
            buffer.clear();
            for (Map.Entry<String, String> entry : state.values.entrySet()) {
                file.add(new Command("SET", entry.getKey(), entry.getValue()));
            }
        }
    }

    static final class Store {
        final Map<String, String> values = new LinkedHashMap<>();
        final Aof aof;
        Store(Aof aof) { this.aof = aof; }
        void set(String key, String value) {
            values.put(key, value);
            if (aof != null) aof.append(new Command("SET", key, value));
        }
        void del(String key) {
            values.remove(key);
            if (aof != null) aof.append(new Command("DEL", key, null));
        }
    }

    static Store recover(Map<String, String> snapshot, List<Command> file) {
        Store store = new Store(null);
        store.values.putAll(snapshot);
        for (Command command : file) {
            if ("SET".equals(command.op())) store.values.put(command.key(), command.value());
            else if ("DEL".equals(command.op())) store.values.remove(command.key());
        }
        return store;
    }

    /** RDB 快照：bgsave 时 fork 出子进程，父进程后续写入不影响快照（Copy-On-Write 视角）。 */
    static Map<String, String> bgsave(Store store) {
        return new HashMap<>(store.values);
    }

    public static void main(String[] args) {
        // 1) ALWAYS：每条写都 fsync，崩溃不丢
        Aof always = new Aof(Fsync.ALWAYS);
        Store alwaysStore = new Store(always);
        alwaysStore.set("a", "1");
        alwaysStore.set("b", "2");
        alwaysStore.set("c", "3");
        Store recoveredAlways = recover(Map.of(), always.file);
        check(recoveredAlways.values.size() == 3, "ALWAYS 不应丢数据");

        // 2) EVERYSEC：每秒刷盘一次；崩溃时缓冲区里的写丢失
        Aof everysec = new Aof(Fsync.EVERYSEC);
        Store everysecStore = new Store(everysec);
        everysecStore.set("a", "1");
        everysecStore.set("b", "2");
        everysecStore.set("c", "3");
        Store lost = recover(Map.of(), everysec.file);
        check(lost.values.isEmpty(), "未刷盘前崩溃应丢 3 条写");
        everysec.flush(); // 模拟下一秒的刷盘
        Store recoveredAfterTick = recover(Map.of(), everysec.file);
        check(recoveredAfterTick.values.size() == 3, "刷盘后应恢复 3 条");

        // 3) NO：交给操作系统，崩溃窗口更大
        Aof noFsync = new Aof(Fsync.NO);
        Store noStore = new Store(noFsync);
        noStore.set("k", "v");
        check(noFsync.file.isEmpty(), "NO 策略不会主动 fsync");
        check(recover(Map.of(), noFsync.file).values.isEmpty(), "NO 策略崩溃会丢数据");

        // 4) RDB 快照 + AOF 增量：先加载快照，再重放快照之后的 AOF
        Aof aof = new Aof(Fsync.ALWAYS);
        Store store = new Store(aof);
        store.set("a", "1");
        store.set("b", "2");
        Map<String, String> snapshot = bgsave(store);
        int snapshotOffset = aof.file.size(); // 快照对应的 AOF 偏移
        store.set("c", "3");
        store.del("a");
        List<Command> tail = aof.file.subList(snapshotOffset, aof.file.size());
        Store recovered = recover(snapshot, tail);
        check(recovered.values.get("b").equals("2"), "快照中的 b 应保留");
        check(recovered.values.get("c").equals("3"), "AOF 增量中的 c 应重放");
        check(!recovered.values.containsKey("a"), "AOF 中的 DEL 应重放");

        // 5) Copy-On-Write：快照后父进程继续写入不影响已生成的快照
        check(snapshot.size() == 2, "快照应只包含 fork 时刻的 2 个键");
        check(store.values.size() == 2, "快照后继续写入不应修改快照");

        // 6) AOF 重写：反复覆盖同一 key 会累积大量命令，重写压缩为一条
        Aof growing = new Aof(Fsync.ALWAYS);
        Store growingStore = new Store(growing);
        for (int i = 0; i < 1000; i++) growingStore.set("hot", String.valueOf(i));
        check(growing.file.size() == 1000, "1000 次覆盖应产生 1000 条命令");
        growing.rewrite(growingStore);
        check(growing.file.size() == 1, "重写后应只剩 1 条: " + growing.file.size());
        Store afterRewrite = recover(Map.of(), growing.file);
        check("999".equals(afterRewrite.values.get("hot")), "重写后状态应一致");

        // 7) 恢复优先级：快照旧、AOF 新，以重放结果为准；没有 AOF 时用快照
        Store onlySnapshot = recover(snapshot, List.of());
        check(onlySnapshot.values.size() == 2 && !onlySnapshot.values.containsKey("c"), "仅快照应不含后续数据");

        System.out.println("PASS RedisPersistenceDemo: fsync policies, loss windows, RDB+AOF replay, COW, rewrite");
    }
}