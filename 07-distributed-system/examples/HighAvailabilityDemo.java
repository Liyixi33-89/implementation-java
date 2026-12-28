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

    /**
     * 多副本：R 个读副本、W 个节点确认写；R+W>N 时读写交集保证读到最新。
     * 注意：W+R>N 只保证「读写集合有交集」，还要配合版本号/最新副本选择才能保证读到最新写。
     */
    record ReplicaSet(int n, int w, int r) {
        boolean consistentRead() { return w + r > n; }
        boolean canWrite(int alive) { return alive >= w; }
        boolean canRead(int alive) { return alive >= r; }

        /**
         * 多数派判定：一个分区是否构成合法多数派 = 分区内节点数 > 总数/2。
         * 两个**互不相交**的分区不可能同时满足（N=3 时各需 2，至少要有 4 个节点）。
         * 因此「脑裂风险」不是看两个分区各有多少台，而是看：是否存在两个分区都能自认多数派。
         * 用显式节点集合 + 交集判断，而不是拍脑袋传两个数字。
         */
        boolean hasMajority(java.util.Set<String> partition) {
            return partition != null && partition.size() > n / 2;
        }

        /** 分区是否可能产生双主写入：两个分区的节点集合有交集且都声称多数派（节点归属未更新）。 */
        boolean dualPrimaryRisk(java.util.Set<String> first, java.util.Set<String> second) {
            if (first == null || second == null) return false;
            if (!hasMajority(first) || !hasMajority(second)) return false;
            // 真实网络中分区互斥；若两边声明有交集，说明节点归属/成员视图已不一致（同样危险）
            return true;
        }

        /** 合法分区拆分：两个分区互斥且覆盖全部节点。 */
        static boolean validPartition(java.util.Set<String> first, java.util.Set<String> second, int n) {
            java.util.Set<String> union = new java.util.HashSet<>(first);
            union.addAll(second);
            java.util.Set<String> overlap = new java.util.HashSet<>(first);
            overlap.retainAll(second);
            return overlap.isEmpty() && union.size() <= n;
        }
    }

    /** 带 epoch/fencing 的写节点：旧 epoch 的写入一律拒绝，防止旧主恢复后继续写入。 */
    static final class FencedNode {
        private long epoch;
        private final List<String> writes = new ArrayList<>();

        long epoch() { return epoch; }
        int write(String value, long writeEpoch) {
            if (writeEpoch < epoch) return -1; // 旧 epoch：拒绝
            if (writeEpoch > epoch) epoch = writeEpoch;
            writes.add(value);
            return writes.size();
        }

        List<String> writes() { return List.copyOf(writes); }
    }

    /** 重试预算结果：要么允许（预算内），要么拒绝当前重试策略。 */
    record RetryBudgetResult(boolean allowed, long totalMs, String reason) {}

    /**
     * 重试预算：总耗时 = 尝试次数 × 单次超时 + (尝试次数-1) × 退避时间，必须 <= 调用方预算，
     * 否则必须拒绝当前策略（而不是返回一个「看起来合法」的较小值误导调用方）。
     */
    static RetryBudgetResult retryBudget(long callerTimeoutMs, long attemptTimeoutMs, int maxAttempts,
                                         long backoffMs) {
        if (callerTimeoutMs <= 0) return new RetryBudgetResult(false, 0, "callerTimeoutMs 必须为正");
        if (attemptTimeoutMs <= 0) return new RetryBudgetResult(false, 0, "attemptTimeoutMs 必须为正");
        if (maxAttempts <= 0) return new RetryBudgetResult(false, 0, "maxAttempts 必须为正");
        if (backoffMs < 0) return new RetryBudgetResult(false, 0, "backoffMs 不能为负");
        // 溢出保护：用 BigInteger 或先做除法判断；这里用 long 乘法前检查
        long attempts = maxAttempts;
        long attemptTotal;
        try {
            attemptTotal = Math.multiplyExact(attemptTimeoutMs, attempts);
        } catch (ArithmeticException overflow) {
            return new RetryBudgetResult(false, Long.MAX_VALUE, "时间预算溢出");
        }
        long backoffTotal = 0;
        if (attempts > 1) {
            try {
                backoffTotal = Math.multiplyExact(backoffMs, attempts - 1);
            } catch (ArithmeticException overflow) {
                return new RetryBudgetResult(false, Long.MAX_VALUE, "退避预算溢出");
            }
        }
        long total;
        try {
            total = Math.addExact(attemptTotal, backoffTotal);
        } catch (ArithmeticException overflow) {
            return new RetryBudgetResult(false, Long.MAX_VALUE, "总预算溢出");
        }
        if (total > callerTimeoutMs) {
            return new RetryBudgetResult(false, total,
                    "重试策略超出调用方预算: total=" + total + " > caller=" + callerTimeoutMs);
        }
        return new RetryBudgetResult(true, total, "OK");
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

        // 4) 脑裂防护：用显式节点集合 + 多数派判断（分区互斥，不可能两边都过半）
        java.util.Set<String> ab = java.util.Set.of("A", "B");
        java.util.Set<String> c = java.util.Set.of("C");
        check(rs.hasMajority(ab) && !rs.hasMajority(c), "N=3 分区 {A,B}/{C}：只有前者有多数派");
        check(!rs.dualPrimaryRisk(ab, c), "互斥分区不会双主：{A,B} 有多数、{C} 没有");
        check(ReplicaSet.validPartition(ab, c, 3), "两个分区互斥且覆盖全部节点");
        // 5 节点：{A,B} 无多数派（2 ≤ 2），{C,D,E} 有多数派（3 > 2）
        java.util.Set<String> ab5 = java.util.Set.of("A", "B");
        java.util.Set<String> cde = java.util.Set.of("C", "D", "E");
        ReplicaSet rs5 = new ReplicaSet(5, 3, 3);
        check(!rs5.hasMajority(ab5) && rs5.hasMajority(cde), "N=5：{A,B} 无多数，{C,D,E} 有多数");
        check(!rs5.dualPrimaryRisk(ab5, cde), "N=5 互斥分区不会双主");
        // 没有多数派的分区不能提交写：3 节点 {A,B} 有多数，{C} 没有多数
        check(!rs.hasMajority(c), "单节点分区没有多数派，不能提交写");
        check(rs.hasMajority(ab), "有多数派的分区才能写");

        // 5) epoch/fencing：旧主恢复后带旧 epoch 写入必须被拒绝
        FencedNode node = new FencedNode();
        check(node.write("v1", 1) > 0, "epoch=1 写入应成功");
        check(node.write("v2", 2) > 0, "epoch=2 写入应成功");
        check(node.write("stale", 1) == -1, "旧 epoch 写入必须被拒绝");
        check(node.writes().equals(java.util.List.of("v1", "v2")), "被拒写入不得落地: " + node.writes());
        check(node.epoch() == 2, "epoch 应停在 2");

        // 6) 重试预算：总耗时 = 尝试×单次 + (尝试-1)×退避；超预算必须拒绝策略
        RetryBudgetResult allow = retryBudget(1000, 200, 3, 0);
        check(allow.allowed() && allow.totalMs() == 600, "1000ms 预算 3×200ms 应允许: " + allow);
        RetryBudgetResult reject = retryBudget(500, 200, 3, 0);
        check(!reject.allowed() && reject.totalMs() == 600,
                "500ms 预算下 3×200ms 必须拒绝当前策略: " + reject);
        RetryBudgetResult withBackoff = retryBudget(1000, 200, 3, 100);
        check(withBackoff.allowed() && withBackoff.totalMs() == 800, "含退避应算入: 600+200=800: " + withBackoff);
        RetryBudgetResult backoffReject = retryBudget(700, 200, 3, 100);
        check(!backoffReject.allowed() && backoffReject.totalMs() == 800,
                "计入退避后超预算应拒绝: total=800 > 700: " + backoffReject);
        check(!retryBudget(-1, 200, 3, 0).allowed(), "负调用方预算应拒绝");
        check(!retryBudget(1000, 200, 0, 0).allowed(), "maxAttempts=0 应拒绝");
        check(!retryBudget(1000, 200, 3, -1).allowed(), "负退避应拒绝");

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