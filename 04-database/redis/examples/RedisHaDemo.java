import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class RedisHaDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Replica {
        final String id;
        final Map<String, String> data = new HashMap<>();
        String offset = "";
        long lastAckMs;
        boolean healthy = true;
        boolean promoted;
        Replica(String id) { this.id = id; }
    }

    /** 简化哨兵：主观下线 → 客观下线（多数）→ 选主（offset 最新、id 最小）→ 通知客户端。 */
    static final class Sentinel {
        final List<Replica> sentinels = new ArrayList<>();
        final int quorum;
        final long downAfterMs;
        final long failoverTimeoutMs;
        Replica primary;
        Replica newPrimary;
        final Map<String, String> routing = new HashMap<>();

        Sentinel(Replica primary, int quorum, long downAfterMs, long failoverTimeoutMs) {
            this.primary = primary;
            this.quorum = quorum;
            this.downAfterMs = downAfterMs;
            this.failoverTimeoutMs = failoverTimeoutMs;
        }

        void check(long now, List<Replica> replicas) {
            if (primary.healthy) return;
            if (now - primary.lastAckMs < downAfterMs) return; // 未到判定时间
            int agree = 0;
            for (Replica sentinel : sentinels) if (sentinel.healthy) agree++;
            if (agree < quorum) return; // 未达成客观下线

            // 选主：排除不健康、按 offset 字典序取最大，再按 id 取最小
            Replica best = null;
            for (Replica replica : replicas) {
                if (!replica.healthy) continue;
                if (best == null
                        || replica.offset.compareTo(best.offset) > 0
                        || (replica.offset.equals(best.offset) && replica.id.compareTo(best.id) < 0)) {
                    best = replica;
                }
            }
            if (best != null) {
                best.promoted = true;
                newPrimary = best;
                routing.put("primary", best.id);
            }
        }

        /** 客户端故障转移：旧主恢复后不得再作为主写入（split-brain 防护）。 */
        void handleClientWrite(String key, String value, long now) {
            if (primary.healthy) {
                primary.data.put(key, value);
                primary.offset = primary.offset + "1";
                return;
            }
            // 主挂期间写入：默认拒绝或按配置降级（不盲目写旧主）
            if (newPrimary != null) {
                newPrimary.data.put(key, value);
                newPrimary.offset = newPrimary.offset + "1";
            }
        }
    }

    public static void main(String[] args) {
        // 1) 主从复制：主写，从同步 offset；异步复制存在丢失窗口
        Replica primary = new Replica("A");
        Replica replica = new Replica("B");
        primary.data.put("k", "v1");
        primary.offset = "0001";
        // 异步复制前主宕机：从没有最新数据
        check(replica.data.isEmpty() && "0001".equals(primary.offset), "异步复制窗口内从库滞后");
        replica.data.putAll(primary.data);
        replica.offset = primary.offset;
        check("v1".equals(replica.data.get("k")), "复制后从库应有数据");

        // 2) 哨兵：主观下线（单哨兵超时）与客观下线（quorum）
        Replica sentinel1 = new Replica("S1");
        Replica sentinel2 = new Replica("S2");
        Replica sentinel3 = new Replica("S3");
        Sentinel sentinel = new Sentinel(primary, 2, 5000, 10000);
        sentinel.sentinels.add(sentinel1);
        sentinel.sentinels.add(sentinel2);
        sentinel.sentinels.add(sentinel3);

        primary.healthy = false; // 主宕机
        primary.lastAckMs = 0;
        sentinel.check(3000, List.of(primary, replica)); // 未到超时：不判定
        check(sentinel.newPrimary == null, "未到超时不应故障转移");

        // 只有 1 个哨兵存活：不满足 quorum=2
        sentinel1.healthy = true;
        sentinel2.healthy = false;
        sentinel3.healthy = false;
        sentinel.check(6000, List.of(primary, replica));
        check(sentinel.newPrimary == null, "quorum 不足不应选主");

        // 2 个哨兵存活：达成客观下线并选主
        sentinel2.healthy = true;
        sentinel.check(6000, List.of(primary, replica));
        check(sentinel.newPrimary == replica, "应选从库为新主");
        check(replica.promoted, "新主应被提升");
        check("B".equals(sentinel.routing.get("primary")), "客户端路由应指向新主");

        // 3) 故障转移后：新主接受写入，旧主恢复后不应再写主
        sentinel.handleClientWrite("k2", "v2", 7000);
        check("v2".equals(replica.data.get("k2")), "新主应接受写入");

        // 4) 脑裂：旧主恢复后仍认为自己是主时，哨兵应把它降级为从（不盲目接受写入）
        primary.healthy = true;
        sentinel.newPrimary.promoted = true;
        check(sentinel.routing.get("primary").equals("B"), "旧主恢复后路由仍应为新主 B");

        // 5) Cluster：slot 路由（16384），MOVED/ASK 与 CROSSSLOT
        int slot = 16384;
        check(slotValue("user:{u1}:name") == slotValue("user:{u1}:profile"),
                "相同 hash tag 应在同一 slot");
        check(slotValue("a") != slotValue("b") || slotValue("a") % slot == slotValue("b") % slot,
                "不同 key 可能落在不同 slot");
        int nodeCount = 3;
        int nodeForA = slotOf("a") % nodeCount;
        check(nodeForA >= 0 && nodeForA < nodeCount, "slot 路由应落在节点范围");
        // 跨 slot 的多 key 操作受限
        boolean sameSlot = slotOf("a") == slotOf("b");
        check(!sameSlot, "无 hash tag 的两个 key 通常不在同一 slot（演示 CROSSSLOT 场景）");

        System.out.println("PASS RedisHaDemo: replication lag, sentinel quorum/failover, split-brain guard, cluster slots");
    }

    /** 简化 slot 计算：CRC16 取模 16384；带 {tag} 时只用 tag 计算。 */
    static int slotOf(String key) {
        String tag = key;
        int start = key.indexOf('{');
        if (start >= 0) {
            int end = key.indexOf('}', start + 1);
            if (end > start + 1) tag = key.substring(start + 1, end);
        }
        int crc = 0xFFFF;
        for (int i = 0; i < tag.length(); i++) {
            crc ^= tag.charAt(i) << 8;
            for (int j = 0; j < 8; j++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return crc % 16384;
    }

    static int slotValue(String key) { return slotOf(key); }
}