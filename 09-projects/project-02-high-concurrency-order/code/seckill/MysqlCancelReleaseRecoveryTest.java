package seckill;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static seckill.SeckillModels.*;

/**
 * 项目二 P02-002 验收：真实 MySQL + 真实 Redis 的「取消后 Redis 释放恢复」失败窗口。
 *
 * 覆盖：
 * 1) MySQL 取消成功（release_state=DB_RELEASE_COMMITTED）但 Redis 释放失败 → 停在 REDIS_RELEASE_PENDING；
 * 2) 重启服务（新连接）后 recover() 补归还 → Redis 可售恢复、release_state=REDIS_RELEASED；
 * 3) 两个恢复执行者**并发抢同一批待恢复记录**（独立准备两条 pending 订单，并发 recover）→ 每条只归还一次；
 * 4) 最终 DB 订单状态 / 释放状态 / 库存流水 / Redis 数量一致，对账 0 差异。
 *
 * 安全：全程 skipReset=true（**不清空 sk 库**），使用唯一 activityId + 唯一用户，避免干扰已有数据。
 * 需 KB_DB_PASSWORD + 本机 MySQL 8.0（3306）与 Redis（6379）；任一不可达时 SKIP + 离线校验，不伪造结果。
 */
public final class MysqlCancelReleaseRecoveryTest {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/sk?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private static String url() {
        return System.getProperty("kb.db.url", System.getenv().getOrDefault("KB_DB_URL", DEFAULT_URL));
    }

    private static String user() {
        return System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root"));
    }

    private static String password() {
        return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", ""));
    }

    public static void main(String[] args) throws Exception {
        if (password() == null || password().isEmpty()) { offline("KB_DB_PASSWORD 未设置"); return; }
        boolean mysqlOk = reachable(3306);
        boolean redisOk = reachable(6379);
        if (!mysqlOk || !redisOk) {
            offline("MySQL=" + mysqlOk + " Redis=" + redisOk);
            return;
        }
        runReal();
    }

    private static boolean reachable(int port) {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void offline(String reason) {
        String schema;
        try {
            schema = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "09-projects/project-02-high-concurrency-order/code/seckill/seckill_schema.sql"));
        } catch (Exception e) {
            schema = "";
        }
        if (!schema.contains("release_state") || !schema.contains("CREATE TABLE sk_orders")) {
            throw new AssertionError("离线 schema 校验失败");
        }
        System.out.println("SKIP seckill.MysqlCancelReleaseRecoveryTest: " + reason);
        System.out.println("PASS seckill.MysqlCancelReleaseRecoveryTest: offline schema check only");
    }

    private static void runReal() throws Exception {
        // 唯一 activityId + 唯一用户：不复用旧 receipt，也不清空 sk 库（skipReset 恒为 true）
        String runId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        long activityId = 500_000L + (Math.abs(runId.hashCode()) % 400_000L);
        try (MysqlSeckillStore store = new MysqlSeckillStore(url(), user(), password(), true);
             RespStockStore redis = new RespStockStore("127.0.0.1", 6379)) {

            // 1) 准备活动：DB 5 件 + Redis 可售 5
            store.createActivity(activityId, 5, 0L);
            redis.setEpoch(epochKey(activityId), 0L);
            redis.setAvailable(stockKey(activityId), 5);

            // 2) 预扣 2 件（真实 MySQL + 真实 Redis）
            SeckillService svc = new SeckillService(store, redis, SeckillService.Fault.NONE);
            ReserveResult r = svc.reserve(activityId, "u-" + runId, 2, 1000L);
            check(r.code() == ReserveCode.QUEUING, "预扣应成功: " + r);
            Order o = store.order(store.reservation(r.reservationNo()).orderNo);
            check(o != null && o.status == OrderStatus.WAIT_PAY, "订单应 WAIT_PAY");
            check(redis.available(stockKey(activityId)) == 3, "Redis 预扣后可售 3: " + redis.available(stockKey(activityId)));

            // 3) Redis 释放失败：DB 取消成功（release_state=DB_RELEASE_COMMITTED→PENDING），Redis 未归还
            FailingReleaseStock failing = new FailingReleaseStock(redis);
            SeckillService crashing = new SeckillService(store, failing, SeckillService.Fault.NONE);
            long released = crashing.cancel(o.orderNo, 1100L);
            check(released == -1, "Redis 释放失败应返回 -1: " + released);
            Order cancelled = store.order(o.orderNo);
            check(cancelled.status == OrderStatus.CANCELLED, "DB 订单应 CANCELLED: " + cancelled.status);
            check(cancelled.releaseState == ReleaseState.REDIS_RELEASE_PENDING,
                    "释放状态应为 REDIS_RELEASE_PENDING: " + cancelled.releaseState);
            check(store.hasFlow("RELEASE", o.reservationNo), "DB RELEASE 流水已存在");
            check(redis.available(stockKey(activityId)) == 3, "Redis 未归还（仍为 3）: " + redis.available(stockKey(activityId)));

            // 4) 重启服务（新连接）：recover() 补归还
            try (MysqlSeckillStore reopened = new MysqlSeckillStore(url(), user(), password(), true)) {
                SeckillService recovered = new SeckillService(reopened, redis, SeckillService.Fault.NONE);
                SeckillService.RecoverySummary summary = recovered.recover(1200L);
                check(summary.released() >= 1, "恢复应补归还: " + summary);
                Order after = reopened.order(o.orderNo);
                check(after.releaseState == ReleaseState.REDIS_RELEASED,
                        "释放状态应推进到 REDIS_RELEASED: " + after.releaseState);
                check(redis.available(stockKey(activityId)) == 5,
                        "Redis 应补回 2 件（5）: " + redis.available(stockKey(activityId)));
            }

            // 5) 并发恢复者：准备第二个待恢复订单（同活动，另 1 件），让两个恢复者同时抢它
            ReserveResult r2 = svc.reserve(activityId, "u2-" + runId, 1, 1500L);
            check(r2.code() == ReserveCode.QUEUING, "第二单预扣应成功: " + r2);
            Order o2 = store.order(store.reservation(r2.reservationNo()).orderNo);
            SeckillService crashing2 = new SeckillService(store, failing, SeckillService.Fault.NONE);
            check(crashing2.cancel(o2.orderNo, 1600L) == -1, "第二单 Redis 释放应失败");
            Order pending2 = store.order(o2.orderNo);
            check(pending2.releaseState == ReleaseState.REDIS_RELEASE_PENDING,
                    "第二单应为 REDIS_RELEASE_PENDING: " + pending2.releaseState);
            int before = redis.available(stockKey(activityId)).intValue();

            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(2);
            AtomicInteger releasedCount = new AtomicInteger();
            try {
                for (int i = 0; i < 2; i++) {
                    pool.submit(() -> {
                        try (MysqlSeckillStore s = new MysqlSeckillStore(url(), user(), password(), true)) {
                            start.await(5, TimeUnit.SECONDS);
                            SeckillService rec = new SeckillService(s, redis, SeckillService.Fault.NONE);
                            releasedCount.addAndGet(rec.recover(1700L).released());
                        } catch (Exception e) {
                            System.out.println("  recoverer error: " + e);
                        } finally {
                            done.countDown();
                        }
                    });
                }
                start.countDown();
                check(done.await(20, TimeUnit.SECONDS), "并发恢复超时");
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
            int afterConcurrent = redis.available(stockKey(activityId)).intValue();
            check(afterConcurrent == before + 1,
                    "并发恢复只归还一次（应 +1）: before=" + before + " after=" + afterConcurrent);
            check(releasedCount.get() == 1, "两个恢复者合计只应实际归还 1 次: " + releasedCount.get());

            // 6) 最终一致 + 对账 0 差异
            try (MysqlSeckillStore finalStore = new MysqlSeckillStore(url(), user(), password(), true)) {
                Order fin = finalStore.order(o.orderNo);
                check(fin.status == OrderStatus.CANCELLED && fin.releaseState == ReleaseState.REDIS_RELEASED,
                        "最终订单状态与释放状态一致: " + fin.status + "/" + fin.releaseState);
                Order fin2 = finalStore.order(o2.orderNo);
                check(fin2.releaseState == ReleaseState.REDIS_RELEASED,
                        "第二单释放状态应 REDIS_RELEASED: " + fin2.releaseState);
                SeckillService svcFinal = new SeckillService(finalStore, redis, SeckillService.Fault.NONE);
                SeckillService.ReconcileReport report = svcFinal.reconcile(activityId, 2000L);
                check(report.diffs() == 0, "对账应 0 差异: " + report.details());
                check(report.boundarySatisfied(), "边界应满足");
            }
            System.out.println("PASS seckill.MysqlCancelReleaseRecoveryTest: real MySQL+Redis cancel release recovery, restart, concurrent recoverers, final consistency");
        }
    }

    /** 模拟 Redis 在 release 阶段不可用（其余操作正常）。 */
    private static final class FailingReleaseStock implements StockStore {
        private final StockStore delegate;
        FailingReleaseStock(StockStore delegate) { this.delegate = delegate; }

        @Override public long release(String stockKey, String releaseReceiptKey, String orderNo, int quantity, long nowMs) {
            throw new IllegalStateException("Redis unavailable during release");
        }
        @Override public long reserve(String stockKey, String receiptKey, String reservationNo, long activityId,
                                      long epoch, int quantity, long nowMs) {
            return delegate.reserve(stockKey, receiptKey, reservationNo, activityId, epoch, quantity, nowMs);
        }
        @Override public Long available(String stockKey) { return delegate.available(stockKey); }
        @Override public long epoch(String epochKey) { return delegate.epoch(epochKey); }
        @Override public void setEpoch(String epochKey, long epoch) { delegate.setEpoch(epochKey, epoch); }
        @Override public void setAvailable(String stockKey, int available) { delegate.setAvailable(stockKey, available); }
        @Override public boolean hasReceipt(String receiptKey) { return delegate.hasReceipt(receiptKey); }
        @Override public void deleteReceipt(String receiptKey) { delegate.deleteReceipt(receiptKey); }
    }
}
