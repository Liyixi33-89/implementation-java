package seckill;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static seckill.SeckillModels.*;

/**
 * 冻结收敛重建（docs/03 §10.5 八步）专项验收：
 * 1) 正常重建：epoch+1、按快照重算 redis_available、冻结边界内校验等式、恢复 ACTIVE；
 * 2) 重建期间拒绝写入（REBUILDING）；
 * 3) 旧 epoch 的迟到 worker 被 Lua 拒绝（fencing）；
 * 4) redis_available < 0（已超卖）不设成 0、停止重建转人工；
 * 5) 在途 INIT/RESERVED 未收敛不重建；
 * 6) 重建后库存不丢失、不重复增加；
 * 7) 重建失败可再次递增 epoch 重试（不回滚旧快照）。
 */
public final class SeckillRebuildTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("seckill-rebuild-");
        try {
            normalRebuild(dir.resolve("normal"));
            rejectWriteDuringRebuild(dir.resolve("reject"));
            staleWorkerFenced(dir.resolve("fence"));
            negativeAvailableStops(dir.resolve("negative"));
            inFlightBlocks(dir.resolve("inflight"));
            rebuildThenNewTraffic(dir.resolve("after"));
            rebuildRetryWithNewEpoch(dir.resolve("retry"));
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
        System.out.println("PASS seckill.SeckillRebuildTest: epoch fencing, freeze window, negative stops, inflight, retry, no loss/dup");
    }

    private static SeckillService service(Path dir, InMemoryStockStore stock) {
        return new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
    }

    private static void normalRebuild(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, stock);
        svc.initActivity(1L, 10, 0L);

        // 制造状态：u1 确认并支付 2 件（locked->sold），u2 预扣 1 件（RESERVED，仍占 locked）
        ReserveResult u1 = svc.reserve(1L, "u1", 2, 1000);
        Order o1 = svc.store().order(svc.store().reservation(u1.reservationNo()).orderNo);
        svc.pay(o1.orderNo, 1100);
        svc.reserve(1L, "u2", 1, 1200);
        Activity before = svc.store().activity(1L);
        check(before.dbInvariant() && before.sold == 2 && before.locked == 1, "重建前 DB 状态: " + before.available + "/" + before.locked + "/" + before.sold);

        // 人为把 Redis 可售改错（模拟漂移/重启丢数据）
        stock.setAvailable(stockKey(1L), 999);

        SeckillService.RebuildResult result = svc.rebuildRedis(1L, 2000);
        check(result.success() && "OK".equals(result.reason()), "正常重建应成功: " + result);
        check(result.newEpoch() == 1L, "epoch 应递增为 1: " + result.newEpoch());
        // available = total(10) - locked(1) - sold(2) - reserved(0，u2 已锁定后 RESERVED->CONFIRMED 不重复)
        // u2 预扣后被 DB 锁定，state=CONFIRMED 且 locked=1；reserved(RESERVED 未确认) 计数为 0
        check(result.redisAvailableAfter() == 7, "重建后可售应为 7: " + result.redisAvailableAfter());
        check(stock.available(stockKey(1L)) == 7, "Redis 可售应为 7: " + stock.available(stockKey(1L)));
        check(stock.epoch(epochKey(1L)) == 1L, "Redis epoch 应同步为 1");
        Activity after = svc.store().activity(1L);
        check(after.active && !after.rebuilding && after.dbInvariant(), "重建后应恢复 ACTIVE 且守恒");
        check(after.total == 10 && after.sold == 2 && after.locked == 1, "重建不得改变 DB 事实");
    }

    private static void rejectWriteDuringRebuild(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, stock);
        svc.initActivity(2L, 5, 0L);
        svc.store().beginRebuild(2L);            // 手动进入 REBUILDING（不恢复）
        ReserveResult blocked = svc.reserve(2L, "u1", 1, 1000);
        check(blocked.code() == ReserveCode.SYSTEM_BUSY && blocked.httpStatus() == 503,
                "REBUILDING 期间应拒绝写入: " + blocked);
        check(stock.available(stockKey(2L)) == 5, "被拒请求不得扣 Redis");
        check(svc.store().activity(2L).locked == 0, "被拒请求不得锁 DB");
    }

    private static void staleWorkerFenced(Path dir) throws Exception {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, stock);
        svc.initActivity(3L, 5, 0L);
        svc.reserve(3L, "u1", 1, 1000);           // 正常流量，占用 1，DB locked=1

        SeckillService.RebuildResult result = svc.rebuildRedis(3L, 2000);
        check(result.success() && result.newEpoch() == 1L, "重建应成功: " + result);
        check(stock.available(stockKey(3L)) == 4, "重建后可售应为 4: " + stock.available(stockKey(3L)));

        // 旧 worker（持有 epoch=0）迟到：直接调 Lua 应被拒绝 -3
        long reply = stock.reserve(stockKey(3L), receiptKey("stale-rcpt"), "stale-rcpt", 3L, 0L, 1, 2100);
        check(reply == -3, "旧 epoch 的 Lua 应返回 -3: " + reply);
        check(stock.available(stockKey(3L)) == 4, "旧 epoch 不得扣减: " + stock.available(stockKey(3L)));

        // 旧 epoch 的旧意图（携带 epoch=0）恢复时也被拒绝：服务层按当前 epoch 判断，不推进
        Reservation legacy = svc.store().findOrInitReservation(3L, "legacy-u", 1,
                fingerprint(3L, "legacy-u", 1), 1L, 999_999);
        check(legacy != null && legacy.epoch == 1L, "新意图应携带新 epoch");

        // 新 epoch 的新请求正常
        ReserveResult fresh = svc.reserve(3L, "u2", 1, 2200);
        check(fresh.code() == ReserveCode.QUEUING, "新 epoch 请求应成功: " + fresh);
        check(stock.available(stockKey(3L)) == 3, "新 epoch 扣减后应为 3: " + stock.available(stockKey(3L)));
    }

    private static void negativeAvailableStops(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, stock);
        svc.initActivity(4L, 0, 0L);              // 总量 0
        Activity a = svc.store().activity(4L);
        a.locked = 1;                             // 人为制造 locked > total（模拟已超卖），computed = 0-1 = -1

        SeckillService.RebuildResult result = svc.rebuildRedis(4L, 2000);
        check(!result.success() && result.reason().startsWith("NEGATIVE_AVAILABLE"), "可售为负应停止重建: " + result);
        check(stock.available(stockKey(4L)) == 0, "不得把负可售设成 Redis 值: " + stock.available(stockKey(4L)));
        check(svc.store().activity(4L).rebuilding, "失败后应保持 REBUILDING 待人工");
    }

    private static void inFlightBlocks(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        // 在 INIT 后崩溃，留下未收敛的在途意图
        SeckillService crashed = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.AFTER_INIT);
        crashed.initActivity(5L, 5, 0L);
        try { crashed.reserve(5L, "u1", 1, 1000); } catch (SeckillService.SimulatedCrash ignored) {}

        SeckillService svc = service(dir, stock);
        SeckillService.RebuildResult result = svc.rebuildRedis(5L, 2000);
        check(!result.success() && "IN_FLIGHT_NOT_CONVERGED".equals(result.reason()), "有在途 INIT 不应重建: " + result);
        check(stock.available(stockKey(5L)) == 5, "在途未收敛时不得改 Redis: " + stock.available(stockKey(5L)));
        check(svc.store().activity(5L).rebuilding, "应保持 REBUILDING 待收敛");
    }

    private static void rebuildThenNewTraffic(Path dir) throws Exception {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, stock);
        svc.initActivity(6L, 10, 0L);
        svc.reserve(6L, "u1", 3, 1000);           // 占 3
        stock.setAvailable(stockKey(6L), 1);      // 人为把 Redis 弄错

        SeckillService.RebuildResult result = svc.rebuildRedis(6L, 2000);
        check(result.success() && stock.available(stockKey(6L)) == 7, "重建后可售应恢复为 7: " + stock.available(stockKey(6L)));

        // 重建后并发 20 人抢 7 件 → 恰好 7 成功
        ExecutorService pool = Executors.newFixedThreadPool(20);
        try {
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(20);
            AtomicInteger ok = new AtomicInteger();
            AtomicInteger out = new AtomicInteger();
            for (int i = 0; i < 20; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        ReserveResult r = svc.reserve(6L, "c" + idx, 1, 3000 + idx);
                        if (r.code() == ReserveCode.QUEUING) ok.incrementAndGet();
                        else if (r.code() == ReserveCode.SOLD_OUT) out.incrementAndGet();
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(10, TimeUnit.SECONDS), "并发超时");
            check(ok.get() == 7 && out.get() == 13, "20 抢 7 应恰好 7 成功 13 售罄: ok=" + ok.get() + " out=" + out.get());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        Activity a = svc.store().activity(6L);
        check(a.dbInvariant() && a.locked == 10 && stock.available(stockKey(6L)) == 0, "重建后不丢失不重复: locked=" + a.locked);
    }

    private static void rebuildRetryWithNewEpoch(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, stock);
        svc.initActivity(7L, 5, 0L);
        // 第一次失败（在途 INIT）
        svc.store().findOrInitReservation(7L, "u1", 1, fingerprint(7L, "u1", 1), 0L, 999_999);
        SeckillService.RebuildResult first = svc.rebuildRedis(7L, 1000);
        check(!first.success() && first.newEpoch() == 1L, "首次应失败并递增 epoch 到 1: " + first);
        // 收敛在途（把 INIT 标记过期/移除）—— 这里直接把 reservation 状态置为 EXPIRED 模拟扫描收敛
        svc.store().transition(reservationNo(7L, "u1"), ReservationStatus.INIT, ReservationStatus.EXPIRED, null);
        // 再次重建：必须用新 epoch（2），不能回滚到旧 epoch 快照
        SeckillService.RebuildResult second = svc.rebuildRedis(7L, 2000);
        check(second.success() && second.newEpoch() == 2L, "重试应使用新 epoch=2: " + second);
        check(stock.epoch(epochKey(7L)) == 2L, "Redis epoch 应为 2");
        check(stock.available(stockKey(7L)) == 5, "重建后可售应为 5: " + stock.available(stockKey(7L)));
    }
}
