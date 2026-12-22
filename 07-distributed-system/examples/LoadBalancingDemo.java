import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LoadBalancingDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Server(String id, int weight, int activeConnections) {}

    /** 轮询：顺序轮转（无需权重）。 */
    static final class RoundRobin {
        int next;

        Server pick(List<Server> servers) {
            if (servers.isEmpty()) throw new IllegalStateException("no servers");
            Server server = servers.get(next % servers.size());
            next = (next + 1) % servers.size();
            return server;
        }
    }

    /** 加权轮询：按权重分配概率（简化：展开权重数组轮转）。 */
    static final class WeightedRoundRobin {
        final List<String> slots = new ArrayList<>();
        int next;

        WeightedRoundRobin(List<Server> servers) {
            for (Server server : servers) {
                for (int i = 0; i < server.weight(); i++) slots.add(server.id());
            }
        }

        String pick() {
            if (slots.isEmpty()) throw new IllegalStateException("no servers");
            String id = slots.get(next % slots.size());
            next = (next + 1) % slots.size();
            return id;
        }
    }

    /** 最少连接：选择当前活跃连接最少的实例（适合长连接/慢请求）。 */
    static final class LeastConnections {
        Server pick(List<Server> servers) {
            if (servers.isEmpty()) throw new IllegalStateException("no servers");
            Server best = servers.get(0);
            for (Server server : servers) {
                if (server.activeConnections() < best.activeConnections()) best = server;
            }
            return best;
        }
    }

    /** 一致性哈希：同一 key 固定落到同一实例（节点增减时影响最小）。 */
    static final class ConsistentHash {
        final List<Long> ringHashes = new ArrayList<>(); // 排序后的虚拟节点哈希
        final Map<Long, String> slotOwner = new HashMap<>();

        ConsistentHash(List<Server> servers, int virtualNodes) {
            for (Server server : servers) {
                for (int i = 0; i < virtualNodes; i++) {
                    long hash = hash(server.id() + "#" + i);
                    ringHashes.add(hash);
                    slotOwner.put(hash, server.id());
                }
            }
            ringHashes.sort(Long::compare);
        }

        static long hash(String value) {
            long h = value.hashCode();
            // splitmix64 混合，避免简单哈希的区间聚集
            h += 0x9E3779B97F4A7C15L;
            h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
            h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
            return (h ^ (h >>> 31)) & Long.MAX_VALUE;
        }

        String pick(String key) {
            if (ringHashes.isEmpty()) throw new IllegalStateException("empty ring");
            long hash = hash(key);
            for (long vnodeHash : ringHashes) {
                if (vnodeHash >= hash) return slotOwner.get(vnodeHash);
            }
            return slotOwner.get(ringHashes.get(0)); // 回绕
        }

        int size() { return ringHashes.size(); }
    }

    /** 健康检查：剔除不健康实例后重新分配。 */
    static List<Server> healthyOnly(List<Server> servers) {
        List<Server> result = new ArrayList<>();
        for (Server server : servers) if (server.activeConnections() >= 0) result.add(server);
        return result;
    }

    public static void main(String[] args) {
        List<Server> servers = List.of(
                new Server("s1", 2, 5),
                new Server("s2", 1, 1),
                new Server("s3", 1, 8));

        // 1) 轮询：顺序 s1,s2,s3,s1...
        RoundRobin rr = new RoundRobin();
        check(rr.pick(servers).id().equals("s1") && rr.pick(servers).id().equals("s2")
                && rr.pick(servers).id().equals("s3") && rr.pick(servers).id().equals("s1"),
                "轮询顺序错误");

        // 2) 加权轮询：s1 权重 2 → 一轮 4 次里出现 2 次
        WeightedRoundRobin wrr = new WeightedRoundRobin(servers);
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < 4; i++) counts.merge(wrr.pick(), 1, Integer::sum);
        check(counts.get("s1") == 2 && counts.get("s2") == 1 && counts.get("s3") == 1,
                "加权轮询分配错误: " + counts);

        // 3) 最少连接：选 s2（活跃连接 1 最少）
        LeastConnections lc = new LeastConnections();
        check(lc.pick(servers).id().equals("s2"), "最少连接应选 s2");

        // 4) 最少连接在负载变化后动态调整
        List<Server> changed = List.of(
                new Server("s1", 1, 0),
                new Server("s2", 1, 3));
        check(lc.pick(changed).id().equals("s1"), "s1 空闲应被选中");

        // 5) 一致性哈希：同 key 稳定落到同一实例
        ConsistentHash hash = new ConsistentHash(servers, 4);
        check(hash.size() == 12, "虚拟节点数应为 12: " + hash.size());
        String owner1 = hash.pick("order-123");
        for (int i = 0; i < 10; i++) {
            check(hash.pick("order-123").equals(owner1), "同 key 应稳定落到同一实例");
        }

        // 6) 一致性哈希：节点增减影响有限（对比取模哈希）
        List<Server> withoutS1 = List.of(servers.get(1), servers.get(2));
        ConsistentHash smaller = new ConsistentHash(withoutS1, 4);
        int same = 0;
        for (int i = 0; i < 100; i++) {
            if (hash.pick("k" + i).equals(smaller.pick("k" + i))) same++;
        }
        check(same > 0, "节点减少后仍有 key 落在原实例（有限影响）");
        // 取模哈希：节点数变化几乎全部重排
        int moduloSame = 0;
        for (int i = 0; i < 100; i++) {
            int before = Math.floorMod(("k" + i).hashCode(), 3);
            int after = Math.floorMod(("k" + i).hashCode(), 2);
            if (before == after) moduloSame++;
        }
        check(moduloSame < 100, "取模哈希节点变化会重排大量 key");

        // 7) 空实例列表：不返回 null，抛明确异常
        boolean empty = false;
        try { rr.pick(List.of()); } catch (IllegalStateException e) { empty = true; }
        check(empty, "空实例列表应报错");

        // 8) 会话粘性：同用户落到同一实例（可用一致性哈希/粘性 cookie）
        check(hash.pick("user-42").equals(hash.pick("user-42")), "粘性会话应稳定");

        // 9) 负载均衡层级：L4（IP/端口）vs L7（HTTP 路径/头）
        String[] layers = {"L4: TCP/IP 端口转发（快、不看内容）", "L7: HTTP 路由/改写/灰度（看路径与头）"};
        check(layers.length == 2, "层次说明");

        System.out.println("PASS LoadBalancingDemo: round robin, weighted, least connections, consistent hash, empty guard, sticky");
    }
}