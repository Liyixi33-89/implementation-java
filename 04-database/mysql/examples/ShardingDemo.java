import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分库分表与在线 DDL 核心权衡示例：
 * 1) 分片键路由（取模分片）与跨分片查询的代价；
 * 2) 跨分片排序/分页需要汇总（全局归并，而不是各分片 LIMIT 后直接拼接）；
 * 3) 拆分键选错导致数据倾斜/广播查询；
 * 4) 在线改表思路：影子表 + 双写 + 回填 + 切流。
 */
public final class ShardingDemo {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Order(long orderId, long userId, int amountCents, long createdAtMs) {}

    /** 简单的取模分片路由器：按分片键哈希到 N 个分片。 */
    static final class ShardingRouter {
        final int shardCount;
        final Map<Integer, List<Order>> shards = new LinkedHashMap<>();

        ShardingRouter(int shardCount) {
            this.shardCount = shardCount;
            for (int i = 0; i < shardCount; i++) shards.put(i, new ArrayList<>());
        }

        int shardOf(long key) {
            return Math.floorMod(Long.hashCode(key), shardCount);
        }

        void insertByOrderId(Order order) {
            shards.get(shardOf(order.orderId())).add(order);
        }

        /** 按分片键点查：只访问一个分片。 */
        Order findById(long orderId) {
            for (Order o : shards.get(shardOf(orderId))) {
                if (o.orderId() == orderId) return o;
            }
            return null;
        }

        /** 按非分片键查询：必须广播到所有分片再合并。 */
        List<Order> findByUserId(long userId) {
            int scanned = 0;
            List<Order> result = new ArrayList<>();
            for (List<Order> shard : shards.values()) {
                scanned++;
                for (Order o : shard) if (o.userId() == userId) result.add(o);
            }
            broadcastScans = scanned;
            return result;
        }

        int broadcastScans;

        /** 跨分片全局排序分页：各分片先取前 N 条再归并（不能各取 LIMIT 后拼接）。 */
        List<Order> globalTopK(int limit) {
            List<Order> candidates = new ArrayList<>();
            for (List<Order> shard : shards.values()) {
                List<Order> sorted = new ArrayList<>(shard);
                sorted.sort(Comparator.comparingLong(Order::createdAtMs).reversed());
                candidates.addAll(sorted.subList(0, Math.min(limit, sorted.size())));
            }
            candidates.sort(Comparator.comparingLong(Order::createdAtMs).reversed());
            return candidates.subList(0, Math.min(limit, candidates.size()));
        }

        int countGlobal(long userId) {
            int count = 0;
            for (List<Order> shard : shards.values()) {
                for (Order o : shard) if (o.userId() == userId) count++;
            }
            return count;
        }
    }

    /** 在线改表（影子表 + 双写 + 回填 + 切流）的简化状态机。 */
    static final class OnlineDdl {
        String activeTable = "orders_v1";
        final Map<String, List<String>> tables = new LinkedHashMap<>();
        boolean dualWrite;
        int backfilled;

        OnlineDdl() {
            tables.put("orders_v1", new ArrayList<>());
            tables.put("orders_v2", new ArrayList<>());
        }

        void write(String value) {
            tables.get(activeTable).add(value);
            if (dualWrite) tables.get("orders_v2").add(value);
        }

        void startBackfill() {
            for (String row : tables.get("orders_v1")) {
                if (!tables.get("orders_v2").contains(row)) {
                    tables.get("orders_v2").add(row);
                    backfilled++;
                }
            }
        }

        void switchTo(String table) {
            if (!tables.get("orders_v2").containsAll(tables.get("orders_v1"))) {
                throw new IllegalStateException("影子表回填未完成，不能切流");
            }
            activeTable = table;
            dualWrite = false; // 切流完成后停止双写，避免同一行写两次
        }
    }

    public static void main(String[] args) {
        ShardingRouter router = new ShardingRouter(4);
        for (long id = 1; id <= 20; id++) {
            router.insertByOrderId(new Order(id, id % 3, (int) (id * 100), 1_000 + id));
        }

        // 1) 分片键点查：单分片命中
        Order found = router.findById(7);
        check(found != null && found.orderId() == 7, "按分片键点查失败");
        check(router.shards.size() == 4, "4 个分片");
        int nonEmpty = 0;
        for (List<Order> shard : router.shards.values()) if (!shard.isEmpty()) nonEmpty++;
        check(nonEmpty == 4, "取模应较均匀分布: " + nonEmpty);

        // 2) 非分片键查询必须广播所有分片
        List<Order> byUser = router.findByUserId(1);
        check(!byUser.isEmpty() && router.broadcastScans == 4, "非分片键查询应广播 4 个分片: " + router.broadcastScans);
        check(byUser.size() == router.countGlobal(1), "跨分片计数应一致");

        // 3) 跨分片全局排序分页：取到的必须真的是全局最新
        List<Order> top3 = router.globalTopK(3);
        check(top3.size() == 3, "应返回 3 条");
        check(top3.get(0).orderId() == 20 && top3.get(1).orderId() == 19 && top3.get(2).orderId() == 18,
                "全局 TopK 应按 createdAt 倒序: " + top3);

        // 4) 反例：每个分片直接取 LIMIT 拼接而不归并 → 顺序错误
        List<Order> naive = new ArrayList<>();
        for (List<Order> shard : router.shards.values()) {
            List<Order> sorted = new ArrayList<>(shard);
            sorted.sort(Comparator.comparingLong(Order::createdAtMs).reversed());
            naive.addAll(sorted.subList(0, Math.min(3, sorted.size())));
        }
        naive = new ArrayList<>(naive.subList(0, 3));
        check(!naive.equals(top3), "各分片 LIMIT 直接拼接会得到错误的全局 TopK: naive=" + naive + ", top3=" + top3);

        // 5) 在线改表：双写 + 回填 + 切流
        OnlineDdl ddl = new OnlineDdl();
        ddl.write("row-1");
        ddl.dualWrite = true;
        ddl.write("row-2");
        check(ddl.tables.get("orders_v2").size() == 1, "双写开始前只写影子表一次");
        ddl.startBackfill();
        check(ddl.backfilled == 1 && ddl.tables.get("orders_v2").containsAll(ddl.tables.get("orders_v1")),
                "回填后影子表应持有全部数据");
        ddl.switchTo("orders_v2");
        ddl.write("row-3");
        check(ddl.activeTable.equals("orders_v2") && ddl.tables.get("orders_v2").size() == 3, "切流后新表应承接写入");

        System.out.println("PASS ShardingDemo: shard routing, broadcast query, global top-k, online DDL shadow table");
    }
}
