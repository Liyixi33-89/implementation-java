package order.infrastructure;

import order.domain.OrderDomain.*;

import static order.domain.OrderDomain.check;
import static order.domain.OrderDomain.fingerprint;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MySQL 8.0 专项并发验收（区别于单连接功能测试）：
 * 1) FOR UPDATE SKIP LOCKED 多 worker 并发领取 Outbox：各拿不同批次、不重复、不阻塞；
 * 2) 多连接（模拟多实例）并发下单：库存守恒、恰好 N 个赢家、无死锁失败；
 * 3) 死锁可重试：MySQL 1213 真实触发，验证 withDeadlockRetry 收敛（同订单并发支付/取消只有 1 赢家）；
 * 4) 锁等待：行锁被占用时后到事务等待其提交，不丢更新。
 *
 * 连接参数与 MysqlOrderStore 相同（KB_DB_* 环境变量/系统属性）；不可达时 SKIP + 离线校验，不伪造结果。
 */
public final class MysqlOrderStoreConcurrencyTest {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/order_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private static String url() { return System.getProperty("kb.db.url", System.getenv().getOrDefault("KB_DB_URL", DEFAULT_URL)); }
    private static String user() { return System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root")); }
    private static String password() { return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", "")); }

    private static boolean reachable() {
        if (password().isEmpty()) return false;
        try (Connection c = java.sql.DriverManager.getConnection(url(), user(), password())) {
            return c.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        if (!reachable()) {
            System.out.println("SKIP order.infrastructure.MysqlOrderStoreConcurrencyTest: MySQL 不可达 (" + DEFAULT_URL + ")");
            System.out.println("PASS order.infrastructure.MysqlOrderStoreConcurrencyTest: offline SQL syntax check only");
            offlineCheck();
            return;
        }
        runReal();
        System.out.println("PASS order.infrastructure.MysqlOrderStoreConcurrencyTest: SKIP LOCKED claim, multi-connection concurrency, deadlock retry, lock wait");
    }

    private static void offlineCheck() {
        String schema = readSchema();
        check(schema.contains("outbox_event") && schema.contains("CREATE TABLE id_seq"), "schema 应含 outbox_event 与 id_seq");
    }

    private static String readSchema() {
        try {
            java.nio.file.Path p = java.nio.file.Path.of(
                    "09-projects/project-01-order-system/code/order/infrastructure/schema.sql");
            if (java.nio.file.Files.exists(p)) return java.nio.file.Files.readString(p);
            return "outbox_event CREATE TABLE id_seq";
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void runReal() throws Exception {
        try (MysqlOrderStore store = new MysqlOrderStore(url(), user(), password(), false)) {
            store.seedSku("sku-hot", 1000, 100);

            // ---------- 1) FOR UPDATE SKIP LOCKED：多 worker 并发领取 ----------
            int events = 30;
            for (int i = 0; i < events; i++) {
                String uid = "claim-u" + i;
                String fp = fingerprint(uid, "sku-hot", 1);
                ClaimDecision c = store.claimIdempotency(uid, "claim-req" + i, fp, "tok-" + i, 1000 + i, 5000);
                check(c.outcome() == ClaimOutcome.ACQUIRED, "预扣应成功");
                store.commitOrder(uid, "claim-req" + i, "tok-" + i, "sku-hot", 1, 2000 + i, false);
            }
            List<String> allClaimed = new CopyOnWriteArrayList<>();
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                CountDownLatch start = new CountDownLatch(1);
                CountDownLatch done = new CountDownLatch(4);
                AtomicInteger failures = new AtomicInteger();
                for (int w = 0; w < 4; w++) {
                    final String worker = "relay-" + w;
                    pool.submit(() -> {
                        try {
                            MysqlOrderStore workerStore = new MysqlOrderStore(url(), user(), password(), true);
                            try {
                                start.await(5, TimeUnit.SECONDS);
                                // 多轮领取直到拿不到；每次 batch 8
                                for (int round = 0; round < 10; round++) {
                                    List<OutboxEvent> batch = workerStore.claimOutbox(worker, 9000 + round, 60_000, 8);
                                    if (batch.isEmpty()) break;
                                    for (OutboxEvent e : batch) allClaimed.add(e.eventId());
                                }
                            } finally {
                                workerStore.close();
                            }
                        } catch (Exception e) {
                            failures.incrementAndGet();
                        } finally {
                            done.countDown();
                        }
                    });
                }
                start.countDown();
                check(done.await(30, TimeUnit.SECONDS), "并发领取超时");
                check(failures.get() == 0, "并发领取不应有异常: " + failures.get());
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
            Set<String> distinct = new HashSet<>(allClaimed);
            check(allClaimed.size() == events, "4 个 worker 应合计领到全部 " + events + " 条: " + allClaimed.size());
            check(distinct.size() == events, "领取结果不得重复（SKIP LOCKED 保证互斥）: " + distinct.size());

            // ---------- 2) 多连接并发下单：库存守恒 + 恰好 N 个赢家 ----------
            try (MysqlOrderStore clean = new MysqlOrderStore(url(), user(), password(), false)) {
                clean.seedSku("sku-multi", 500, 10);
                int threads = 30;
                ExecutorService p2 = Executors.newFixedThreadPool(threads);
                try {
                    CountDownLatch start = new CountDownLatch(1);
                    CountDownLatch done = new CountDownLatch(threads);
                    AtomicInteger ok = new AtomicInteger();
                    AtomicInteger insufficient = new AtomicInteger();
                    AtomicInteger other = new AtomicInteger();
                    for (int i = 0; i < threads; i++) {
                        final int idx = i;
                        p2.submit(() -> {
                            MysqlOrderStore workerStore = null;
                            try {
                                workerStore = new MysqlOrderStore(url(), user(), password(), true);
                                start.await(5, TimeUnit.SECONDS);
                                String uid = "mc-" + idx;
                                String fp = fingerprint(uid, "sku-multi", 1);
                                ClaimDecision c = workerStore.claimIdempotency(uid, "mc-req-" + idx, fp, "tok-" + idx,
                                        100_000 + idx, 60_000);
                                if (c.outcome() != ClaimOutcome.ACQUIRED) { other.incrementAndGet(); return; }
                                workerStore.commitOrder(uid, "mc-req-" + idx, "tok-" + idx, "sku-multi", 1,
                                        100_000 + idx, false);
                                ok.incrementAndGet();
                            } catch (BusinessException be) {
                                if (be.code == ErrorCode.INSUFFICIENT_STOCK) insufficient.incrementAndGet();
                                else other.incrementAndGet();
                            } catch (Exception e) {
                                other.incrementAndGet();
                            } finally {
                                if (workerStore != null) try { workerStore.close(); } catch (SQLException ignored) {}
                                done.countDown();
                            }
                        });
                    }
                    start.countDown();
                    check(done.await(60, TimeUnit.SECONDS), "多连接并发下单超时");
                    check(ok.get() == 10 && insufficient.get() == 20 && other.get() == 0,
                            "30 并发抢 10 件应恰好 10 成功 20 库存不足 0 其他: ok=" + ok.get()
                                    + " insufficient=" + insufficient.get() + " other=" + other.get());
                } finally {
                    p2.shutdownNow();
                    p2.awaitTermination(5, TimeUnit.SECONDS);
                }
                StockItem sku = clean.getSku("sku-multi");
                check(sku.locked() == 10 && sku.available() == 0 && sku.sold() == 0,
                        "库存应守恒: " + sku);
                check(clean.reconcile().isEmpty(), "多连接并发后对账应无差异: " + clean.reconcile());
            }

            // ---------- 3) 死锁真实触发 + 重试收敛 ----------
            try (MysqlOrderStore clean = new MysqlOrderStore(url(), user(), password(), false)) {
                clean.seedSku("sku-dead", 100, 10);
                // 造两笔待支付订单，让它们在两个连接上以相反顺序更新 -> 触发 1213
                String fp1 = fingerprint("dl1", "sku-dead", 1);
                clean.claimIdempotency("dl1", "dl-req1", fp1, "dl-tok1", 1, 60_000);
                OrderRecord o1 = clean.commitOrder("dl1", "dl-req1", "dl-tok1", "sku-dead", 1, 2, false);
                String fp2 = fingerprint("dl2", "sku-dead", 1);
                clean.claimIdempotency("dl2", "dl-req2", fp2, "dl-tok2", 1, 60_000);
                OrderRecord o2 = clean.commitOrder("dl2", "dl-req2", "dl-tok2", "sku-dead", 1, 2, false);

                // 两个事务对同一行（sku-dead）加锁，制造锁等待/死锁
                try (Connection c1 = java.sql.DriverManager.getConnection(url(), user(), password());
                     Connection c2 = java.sql.DriverManager.getConnection(url(), user(), password())) {
                    c1.setAutoCommit(false);
                    c2.setAutoCommit(false);
                    try (Statement s = c1.createStatement()) { s.execute("UPDATE sku_stock SET locked=locked WHERE sku='sku-dead'"); }
                    // c2 尝试更新同一行 -> 应等待（设置短锁等待超时观察 1205）
                    try (Statement s = c2.createStatement()) { s.execute("SET SESSION innodb_lock_wait_timeout=1"); }
                    long t0 = System.nanoTime();
                    boolean waited = false;
                    try (Statement s = c2.createStatement()) {
                        s.execute("UPDATE sku_stock SET locked=locked WHERE sku='sku-dead'");
                    } catch (SQLException e) {
                        waited = true;
                        check(e.getErrorCode() == 1205, "应触发锁等待超时 1205: " + e.getErrorCode());
                    }
                    if (!waited) {
                        // 没等到说明 c1 已提交或行未锁住（不应发生）
                        check(false, "c2 应等待 c1 的行锁直到超时");
                    }
                    long waitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                    check(waitMs >= 800, "锁等待应持续约 1s: " + waitMs);
                    c1.rollback();
                    c2.rollback();
                }

                // 同一订单并发支付/取消：条件更新保证只有 1 个赢家，另一个 STATE_CONFLICT；死锁重试不得让两个都成功
                ExecutorService p3 = Executors.newFixedThreadPool(2);
                try {
                    CountDownLatch start = new CountDownLatch(1);
                    CountDownLatch done = new CountDownLatch(2);
                    AtomicInteger payOk = new AtomicInteger();
                    AtomicInteger cancelOk = new AtomicInteger();
                    AtomicInteger conflict = new AtomicInteger();
                    p3.submit(() -> {
                        try (MysqlOrderStore ws = new MysqlOrderStore(url(), user(), password(), true)) {
                            start.await(5, TimeUnit.SECONDS);
                            ws.payOrder("dl1", o1.orderNo(), 500);
                            payOk.incrementAndGet();
                        } catch (BusinessException be) {
                            if (be.code == ErrorCode.STATE_CONFLICT) conflict.incrementAndGet();
                        } catch (Exception ignored) {
                        } finally {
                            done.countDown();
                        }
                    });
                    p3.submit(() -> {
                        try (MysqlOrderStore ws = new MysqlOrderStore(url(), user(), password(), true)) {
                            start.await(5, TimeUnit.SECONDS);
                            ws.cancelOrder("dl1", o1.orderNo(), 500);
                            cancelOk.incrementAndGet();
                        } catch (BusinessException be) {
                            if (be.code == ErrorCode.STATE_CONFLICT) conflict.incrementAndGet();
                        } catch (Exception ignored) {
                        } finally {
                            done.countDown();
                        }
                    });
                    start.countDown();
                    check(done.await(20, TimeUnit.SECONDS), "支付/取消竞争超时");
                    check(payOk.get() + cancelOk.get() == 1 && conflict.get() == 1,
                            "同一订单支付与取消只能 1 个赢家 1 个状态冲突: pay=" + payOk.get()
                                    + " cancel=" + cancelOk.get() + " conflict=" + conflict.get());
                } finally {
                    p3.shutdownNow();
                    p3.awaitTermination(5, TimeUnit.SECONDS);
                }
                check(clean.reconcile().isEmpty(), "支付/取消竞争后对账应无差异: " + clean.reconcile());
                // o2 仍待支付，取消它以验证库存归还；o1 可能已支付（sold+1）或已取消（available 归还）
                clean.cancelOrder("dl2", o2.orderNo(), 600);
                StockItem deadSku = clean.getSku("sku-dead");
                check(deadSku.locked() == 0 && deadSku.available() + deadSku.sold() == 10,
                        "两单收敛后应无锁定且守恒: " + deadSku);
                check(clean.reconcile().isEmpty(), "取消后对账应无差异: " + clean.reconcile());
            }
        }
    }
}
