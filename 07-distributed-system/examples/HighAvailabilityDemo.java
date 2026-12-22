import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class HighAvailabilityDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 主备切换：健康检查失败 → 自动切换；原主恢复后不自动抢回（防抖动）。 */
    static final class PrimaryStandby {
        String primary;
        String standby;
        final List<String> events = new ArrayList<>();

        PrimaryStandby(String primary, String standby) {
            this.primary = primary;
            this.standby = standby;
        }

        void failover(String failed) {
            if (!failed.equals(primary)) return;
            String oldPrimary = primary;
            primary = standby;
            standby = oldPrimary;
            events.add("failover:" + oldPrimary + "->" + primary);
        }

        /** 原主恢复：作为备机回归（不自动切回，避免来回抖动）。 */
        void recover(String recovered) {
            if (recovered.equals(standby)) events.add("recovered-as-standby:" + recovered);
        }
    }

    /** 多副本：R 个读副本、W 个节点确认写；R+W>N 时读写交集保证读到最新。 */
    record ReplicaSet(int n, int w, int r) {
        boolean consistentRead() { return w + r > n; }
        boolean canWrite(int alive) { return alive >= w; }
        boolean canRead(int alive) { return alive >= r; }
        boolean shouldSplitBrain(int aliveInFirst, int aliveInSecond, int total) {
            return aliveInFirst > total / 2 && aliveInSecond > total / 2;
        }
    }

    /** 超时重试预算：重试 + 超时必须小于调用方预算，避免重试风暴。 */
    static long retryBudget(long callerTimeoutMs, long attemptTimeoutMs, int maxAttempts) {
        return Math.min(callerTimeoutMs, attemptTimeoutMs * maxAttempts) ;
    }

    /** 可用性算式：串联组件可用性相乘，并联（冗余）提高可用性。 */
    static double serialAvailability(double... a) {
        double result = 1;
        for (double v : a) result *= v;
        return result;
    }

    static double parallelAvailability(double single) {
        return 1 - (1 - single) * (1 - single); // 两个独立副本
    }

    /** 幂等重试：超时后重试同一请求，最多 N 次；配合幂等键。 */
    static int executeWithRetry(boolean[] outcomes, int maxAttempts) {
        int attempts = 0;
        for (boolean ok : outcomes) {
            attempts++;
            if (ok || attempts >= maxAttempts) return attempts;
        }
        return attempts;
    }

    public static void main(String[] args) {
        // 1) 主备切换：主故障 → 备接管；原主恢复不抢回
        PrimaryStandby ps = new PrimaryStandby("node-a", "node-b");
        ps.failover("node-a");
        check(ps.primary.equals("node-b") && ps.standby.equals("node-a"), "切换后主备应互换");
        check(ps.events.contains("failover:node-a->node-b"), "应记录切换事件");
        ps.recover("node-a");
        check(ps.primary.equals("node-b"), "原主恢复不应抢回");
        check(ps.events.contains("recovered-as-standby:node-a"), "应记录作为备机回归");

        // 2) 主备切换：备机故障不影响主
        PrimaryStandby ps2 = new PrimaryStandby("a", "b");
        ps2.failover("b");
        check(ps2.primary.equals("a"), "备机故障不应触发切换");
        check(ps2.events.isEmpty(), "不应有切换事件");

        // 3) 读写副本：N=3, W=2, R=2 → W+R>N 保证一致性
        ReplicaSet rs = new ReplicaSet(3, 2, 2);
        check(rs.consistentRead(), "W+R>N 应保证读写交集");
        check(rs.canWrite(2) && !rs.canWrite(1), "存活 2 可写、1 不可写");
        check(rs.canRead(2) && !rs.canRead(1), "存活 2 可读、1 不可读");
        check(!new ReplicaSet(3, 1, 1).consistentRead(), "W+R<=N 不保证一致");

        // 4) 脑裂防护：两个分区都认为自己是多数 → 拒绝
        check(rs.shouldSplitBrain(2, 2, 3), "两个分区各 2 台应视为脑裂风险（需 quorum 3）");
        check(!rs.shouldSplitBrain(2, 1, 3), "只有一区多数不应脑裂");

        // 5) 重试预算：单次 200ms、最多 3 次、调用方预算 1000ms → 600ms
        check(retryBudget(1000, 200, 3) == 600, "重试预算计算错误");
        check(retryBudget(500, 200, 3) == 500, "预算应取调用方与重试总时长的较小值");

        // 6) 可用性计算：两个 99% 组件串联 → 98.01%；2 副本并联 → 99.99%
        double serial = serialAvailability(0.99, 0.99);
        check(Math.abs(serial - 0.9801) < 1e-9, "串联可用性错误: " + serial);
        double parallel = parallelAvailability(0.99);
        check(Math.abs(parallel - 0.9999) < 1e-9, "并联可用性错误: " + parallel);
        check(parallel > 0.99, "冗余副本应提高可用性");

        // 7) 幂等重试：第 1 次失败、第 2 次成功
        int attempts = executeWithRetry(new boolean[]{false, true, false}, 3);
        check(attempts == 2, "应在第 2 次成功停止: " + attempts);
        int exhausted = executeWithRetry(new boolean[]{false, false, false, false}, 3);
        check(exhausted == 3, "超过重试上限应停止: " + exhausted);

        // 8) 降级开关：依赖不可用时走降级结果，而不是报错拖垮入口
        Map<String, String> fallback = new HashMap<>();
        fallback.put("recommend", "[]");
        fallback.put("price", "缓存价");
        check(fallback.containsKey("recommend") && fallback.get("recommend").equals("[]"), "降级结果应可用");

        System.out.println("PASS HighAvailabilityDemo: failover without flap, quorum read/write, split-brain, retry budget, availability math, fallback");
    }
}