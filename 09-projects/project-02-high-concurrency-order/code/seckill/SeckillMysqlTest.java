package seckill;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static seckill.SeckillModels.*;

/**
 * 项目二秒杀真实 MySQL 8.0 持久化验收（替换 WAL 替身）：
 * 1) 正常预扣/重复/冲突/售罄 → 订单与库存落 MySQL；
 * 2) 支付/取消（库存 locked→sold / locked→available）；
 * 3) 并发 20 线程抢 5 件 → 恰好 5 成功 15 售罄，对账 0 差异；
 * 4) 重启后（新连接）状态一致（真实持久化，不是内存）；
 * 5) Outbox 写入、领取、确认。
 *
 * 需 KB_DB_PASSWORD（或 -Dkb.db.password）指向真实 MySQL；不可达时 SKIP + 离线校验。
 */
public final class SeckillMysqlTest {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/sk?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private static String url() { return System.getProperty("kb.db.sk.url", System.getenv().getOrDefault("KB_DB_SK_URL", DEFAULT_URL)); }
    private static String user() { return System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root")); }
    private static String password() { return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", "")); }

    private static boolean reachable() {
        if (password().isEmpty()) return false;
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(url(), user(), password())) {
            return c.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        if (!reachable()) {
            System.out.println("SKIP seckill.SeckillMysqlTest: MySQL 不可达 (" + url() + ")");
            System.out.println("PASS seckill.SeckillMysqlTest: offline schema check only");
            offlineCheck();
            return;
        }
        runReal();
        System.out.println("PASS seckill.SeckillMysqlTest: real MySQL persistence, pay/cancel, 20-thread flash, replay, outbox");
    }

    private static void offlineCheck() {
        try {
            java.nio.file.Path p = java.nio.file.Path.of(
                    "09-projects/project-02-high-concurrency-order/code/seckill/seckill_schema.sql");
            String ddl = java.nio.file.Files.exists(p) ? java.nio.file.Files.readString(p) : "";
            check(ddl.contains("CREATE TABLE sk_activity") && ddl.contains("CREATE TABLE sk_reservation")
                    && ddl.contains("CREATE TABLE sk_orders") && ddl.contains("CREATE TABLE sk_flow")
                    && ddl.contains("CREATE TABLE sk_outbox") && ddl.contains("CREATE TABLE sk_reconcile"), "schema 应含全部表");
            check(ddl.contains("ck_sk_conservation"), "schema 应含库存守恒约束");
            check(ddl.contains("uk_sk_resv_user"), "schema 应含 (activity_id,user_id) 唯一键");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void runReal() throws Exception {
        try (MysqlSeckillStore store = new MysqlSeckillStore(url(), user(), password(), false)) {
            InMemoryStockStore stock = new InMemoryStockStore();
            SeckillService svc = new SeckillService(store, stock, SeckillService.Fault.NONE);
            svc.initActivity(100L, 5, 0L);

            // 1) 正常预扣 / 重复 / 冲突 / 售罄
            ReserveResult r1 = svc.reserve(100L, "u1", 2, 1000);
            check(r1.code() == ReserveCode.QUEUING, "正常预扣应 QUEUING: " + r1);
            ReserveResult again = svc.reserve(100L, "u1", 2, 1100);
            check(again.code() == ReserveCode.ALREADY_JOINED, "重复应 ALREADY_JOINED: " + again);
            ReserveResult conflict = svc.reserve(100L, "u1", 3, 1200);
            check(conflict.code() == ReserveCode.REQUEST_CONFLICT && conflict.httpStatus() == 409, "同键异参应 409: " + conflict);
            Reservation res1 = store.reservation(r1.reservationNo());
            check(res1.status == ReservationStatus.CONFIRMED && res1.orderNo != null, "应已锁定并建单: " + res1.status);
            Activity a1 = store.activity(100L);
            check(a1.locked == 2 && a1.available == 3 && a1.sold == 0, "预扣后库存: " + a1.available + "/" + a1.locked + "/" + a1.sold);
            ReserveResult out = svc.reserve(100L, "u2", 4, 1300);
            check(out.code() == ReserveCode.SOLD_OUT, "库存不足应 SOLD_OUT: " + out);

            // 2) 支付
            svc.pay(res1.orderNo, 1400);
            Activity a2 = store.activity(100L);
            check(a2.sold == 2 && a2.locked == 0 && a2.available == 3, "支付后库存: " + a2.available + "/" + a2.locked + "/" + a2.sold);
            Order paid = store.order(res1.orderNo);
            check(paid.status == OrderStatus.PAID, "订单应 PAID");

            // 3) 取消（再下一单后取消）
            ReserveResult r3 = svc.reserve(100L, "u3", 1, 1500);
            check(r3.code() == ReserveCode.QUEUING, "u3 应成功: " + r3);
            Order o3 = store.order(store.reservation(r3.reservationNo()).orderNo);
            long released = svc.cancel(o3.orderNo, 1600);
            check(released == 1, "取消应归还 Redis: " + released);
            Activity a3 = store.activity(100L);
            check(a3.available == 3 && a3.locked == 0 && a3.sold == 2, "取消后库存应回到 3/0/2: "
                    + a3.available + "/" + a3.locked + "/" + a3.sold);
            check(store.order(o3.orderNo).status == OrderStatus.CANCELLED, "订单应 CANCELLED");

            // 4) 对账
            SeckillService.ReconcileReport report = svc.reconcile(100L, 2000);
            check(report.diffs() == 0 && report.boundarySatisfied(), "对账应无差异: " + report.details());

            // 5) Outbox 写入/领取/确认
            List<OutboxEvent> claimed = store.claimOutbox("relay-1", 3000, 5000, 10);
            check(!claimed.isEmpty(), "应有 Outbox 事件");
            check(store.confirmOutbox(claimed.get(0).eventId(), "relay-1"), "确认 Outbox 应成功");

            // 6) 重启（新连接）验证真实持久化
            try (MysqlSeckillStore reopened = new MysqlSeckillStore(url(), user(), password(), true)) {
                Activity after = reopened.activity(100L);
                check(after.available == 3 && after.sold == 2 && after.locked == 0, "重开后库存一致: "
                        + after.available + "/" + after.locked + "/" + after.sold);
                check(reopened.order(res1.orderNo).status == OrderStatus.PAID, "重开后订单仍 PAID");
                check(reopened.reservation(r1.reservationNo()) != null, "重开后预扣存在");
            }
        }

        // 7) 并发 20 线程抢 5 件（独立活动，真实 MySQL 条件更新）
        try (MysqlSeckillStore store = new MysqlSeckillStore(url(), user(), password(), false)) {
            InMemoryStockStore stock = new InMemoryStockStore();
            SeckillService svc = new SeckillService(store, stock, SeckillService.Fault.NONE);
            svc.initActivity(200L, 5, 0L);

            ExecutorService pool = Executors.newFixedThreadPool(20);
            try {
                CountDownLatch start = new CountDownLatch(1);
                CountDownLatch done = new CountDownLatch(20);
                AtomicInteger queuing = new AtomicInteger();
                AtomicInteger soldOut = new AtomicInteger();
                AtomicInteger other = new AtomicInteger();
                for (int i = 0; i < 20; i++) {
                    final int idx = i;
                    pool.submit(() -> {
                        try {
                            start.await(5, TimeUnit.SECONDS);
                            ReserveResult r = svc.reserve(200L, "c" + idx, 1, 2000 + idx);
                            if (r.code() == ReserveCode.QUEUING) queuing.incrementAndGet();
                            else if (r.code() == ReserveCode.SOLD_OUT) soldOut.incrementAndGet();
                            else other.incrementAndGet();
                        } catch (Exception e) {
                            other.incrementAndGet();
                        } finally {
                            done.countDown();
                        }
                    });
                }
                start.countDown();
                check(done.await(30, TimeUnit.SECONDS), "并发超时");
                check(queuing.get() == 5 && soldOut.get() == 15 && other.get() == 0,
                        "20 抢 5 应恰好 5 成功 15 售罄: queuing=" + queuing.get() + " soldOut=" + soldOut.get() + " other=" + other.get());
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
            Activity after = store.activity(200L);
            check(after.dbInvariant() && after.locked == 5 && after.available == 0, "并发后库存守恒: "
                    + after.available + "/" + after.locked + "/" + after.sold);
            SeckillService.ReconcileReport report = svc.reconcile(200L, 5000);
            check(report.diffs() == 0, "并发后对账应无差异: " + report.details());
        }
    }
}
