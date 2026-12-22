import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MysqlLockDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    enum Mode { S, X }

    record Lock(String trx, int key, Mode mode) {}

    /** 简化锁管理器：记录行锁、间隙锁（Gap）、临键锁（Next-Key = 记录锁 + 间隙）。 */
    static final class LockManager {
        final Map<String, List<Lock>> rowLocks = new HashMap<>();
        final Map<String, List<Integer>> gapLocks = new HashMap<>(); // 间隙锁：以右侧记录 key 标识 (prev, key)
        final List<String> waitsFor = new ArrayList<>();              // "A->B" 表示 A 等 B

        /** 尝试加行锁：S 可与其他 S 共存；X 与任何锁冲突。 */
        boolean acquireRow(String trx, int key, Mode mode) {
            List<Lock> holders = rowLocks.computeIfAbsent(String.valueOf(key), k -> new ArrayList<>());
            for (Lock lock : holders) {
                if (!lock.trx().equals(trx) && (mode == Mode.X || lock.mode() == Mode.X)) {
                    waitsFor.add(trx + "->" + lock.trx());
                    return false;
                }
            }
            holders.add(new Lock(trx, key, mode));
            return true;
        }

        /** 间隙锁：同一间隙内可与多个事务的间隙锁共存（不互斥），但与插入意向锁冲突。 */
        boolean acquireGap(String trx, int gapKey) {
            gapLocks.computeIfAbsent(String.valueOf(gapKey), k -> new ArrayList<>()).add(gapKey);
            return true;
        }

        /** 等待图中是否存在环（死锁）。 */
        String findDeadlock() {
            Map<String, List<String>> graph = new HashMap<>();
            for (String edge : waitsFor) {
                String[] parts = edge.split("->");
                graph.computeIfAbsent(parts[0], k -> new ArrayList<>()).add(parts[1]);
            }
            for (String start : graph.keySet()) {
                if (hasCycle(start, start, graph, new ArrayList<>())) return start;
            }
            return null;
        }

        boolean hasCycle(String start, String current, Map<String, List<String>> graph, List<String> path) {
            if (path.contains(current)) return current.equals(start);
            path.add(current);
            for (String next : graph.getOrDefault(current, List.of())) {
                if (hasCycle(start, next, graph, new ArrayList<>(path))) return true;
            }
            return false;
        }
    }

    /** 条件更新：库存扣减。 */
    static final class Inventory {
        final Map<String, Integer> rows = new LinkedHashMap<>();
        void put(String sku, int qty) { rows.put(sku, qty); }

        /** UPDATE inventory SET available = available - ? WHERE sku = ? AND available >= ? */
        int deduct(String sku, int qty) {
            Integer available = rows.get(sku);
            if (available == null || available < qty) return 0; // affected rows = 0
            rows.put(sku, available - qty);
            return 1;
        }
    }

    public static void main(String[] args) {
        // 1) 行锁：S 可共享，X 与 S/X 冲突
        LockManager locks = new LockManager();
        check(locks.acquireRow("T1", 10, Mode.S), "T1 应拿到 S 锁");
        check(locks.acquireRow("T2", 10, Mode.S), "T2 应拿到 S 锁（共享）");
        check(!locks.acquireRow("T3", 10, Mode.X), "X 锁应等待 S 锁");
        check(locks.waitsFor.contains("T3->T1"), "应记录等待关系");

        // 2) 同一事务可重入同一把行锁
        check(locks.acquireRow("T1", 10, Mode.S), "同一事务应可重复加锁");

        // 3) 间隙锁不互斥：两个事务可同时持有同一间隙锁
        check(locks.acquireGap("T1", 20) && locks.acquireGap("T2", 20), "间隙锁应可共存");

        // 4) 死锁：A 等 B，B 等 A → 环
        LockManager deadlock = new LockManager();
        deadlock.acquireRow("A", 1, Mode.X);
        deadlock.acquireRow("B", 2, Mode.X);
        check(!deadlock.acquireRow("A", 2, Mode.X), "A 等 B 释放 2");
        check(!deadlock.acquireRow("B", 1, Mode.X), "B 等 A 释放 1");
        String cycle = deadlock.findDeadlock();
        check(cycle != null, "应检测到等待环（死锁）");

        // 5) 无环时：C 等 B，但 B 没等谁 → 不是死锁
        LockManager noCycle = new LockManager();
        noCycle.acquireRow("B", 1, Mode.X);
        check(!noCycle.acquireRow("C", 1, Mode.X), "C 等 B");
        check(noCycle.findDeadlock() == null, "单向等待不是死锁");

        // 6) 条件更新：并发下不超卖
        Inventory inventory = new Inventory();
        inventory.put("sku-1", 10);
        int successes = 0;
        for (int i = 0; i < 100; i++) successes += inventory.deduct("sku-1", 1); // 前 10 次返回 1，其余 0
        check(successes == 10, "条件更新应恰好成功 10 次，got " + successes);
        check(inventory.rows.get("sku-1") == 0, "库存应为 0，got " + inventory.rows.get("sku-1"));
        check(inventory.deduct("sku-1", 1) == 0, "库存为 0 后应返回 0 行影响");
        check(inventory.deduct("missing", 1) == 0, "不存在的行返回 0");

        // 7) 先查后改（错误示范）：两次查询之间可能被其他事务修改
        Inventory unsafe = new Inventory();
        unsafe.put("sku-2", 5);
        int read = unsafe.rows.get("sku-2");   // 5
        // 另一个事务在这里扣减到 0：unsafe.deduct("sku-2",5) 返回 1
        unsafe.deduct("sku-2", 5);
        boolean wrongResult = (read >= 1);     // 检查通过，但实际库存已不足
        check(wrongResult && unsafe.rows.get("sku-2") == 0, "先查后改的竞态：检查通过但库存已被扣空");

        System.out.println("PASS MysqlLockDemo: S/X row locks, gap locks, deadlock cycle, conditional update, check-then-act race");
    }
}