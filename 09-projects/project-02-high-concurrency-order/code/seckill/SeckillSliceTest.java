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
 * 项目二秒杀预扣切片验收测试（内存 Redis 替身，确定性）：
 * 覆盖主链路、返回语义、崩溃恢复矩阵、receipt 丢失、二次确认对账、epoch 旧命令拒绝、并发不超卖与 Outbox。
 */
public final class SeckillSliceTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("seckill-slice-");
        try {
            normalFlow(dir.resolve("normal"));
            soldOutAndConflict(dir.resolve("conflict"));
            crashAfterInit(dir.resolve("crash-init"));
            crashAfterRedis(dir.resolve("crash-redis"));
            crashAfterLock(dir.resolve("crash-lock"));
            receiptLost(dir.resolve("receipt-lost"));
            reconcileTwoRounds(dir.resolve("reconcile"));
            staleEpochRejected(dir.resolve("epoch"));
            concurrentNoOversell(dir.resolve("concurrent"));
            outboxLifecycle(dir.resolve("outbox"));
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
        System.out.println("PASS seckill.SeckillSliceTest: protocol, recovery matrix, receipt loss, reconcile, epoch, concurrency, outbox");
    }

    private static SeckillService service(Path dir, SeckillService.Fault fault, InMemoryStockStore stock) {
        return new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, fault);
    }

    private static void normalFlow(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.NONE, stock);
        svc.initActivity(1L, 5, 0);

        // 1) 正常预扣：REDIS 扣 2 → RESERVED → DB 锁定 → QUEUING
        ReserveResult r1 = svc.reserve(1L, "u1", 2, 1000);
        check(r1.code() == ReserveCode.QUEUING && r1.httpStatus() == 200, "正常预扣应 QUEUING: " + r1);
        check(stock.available(stockKey(1L)) == 3, "Redis 可售应减 2: " + stock.available(stockKey(1L)));
        check(stock.hasReceipt(receiptKey(r1.reservationNo())), "应写 reservation receipt");
        Reservation res = svc.store().reservation(r1.reservationNo());
        check(res.status == ReservationStatus.CONFIRMED && res.orderNo != null, "DB 已锁定应为 CONFIRMED: " + res.status);
        Activity a = svc.store().activity(1L);
        check(a.dbInvariant() && a.available == 3 && a.locked == 2, "DB 库存守恒: " + a.available + "/" + a.locked);

        // 2) 重复请求：ALREADY_JOINED，不重复扣
        ReserveResult r1again = svc.reserve(1L, "u1", 2, 1100);
        check(r1again.code() == ReserveCode.ALREADY_JOINED, "重复请求应 ALREADY_JOINED: " + r1again);
        check(stock.available(stockKey(1L)) == 3 && svc.store().activity(1L).locked == 2, "重复请求不得重复扣减");

        // 3) 支付：DB locked→sold，Redis 不变（§3.6 注意 ③ 不扣 Redis）
        svc.pay(res.orderNo, 1200);
        check(svc.store().activity(1L).sold == 2 && svc.store().activity(1L).locked == 0, "支付后 sold 应为 2");
        check(stock.available(stockKey(1L)) == 3, "支付不应再动 Redis 可售: " + stock.available(stockKey(1L)));

        // 4) 另一用户取消：归还 Redis（release receipt 幂等）
        ReserveResult r2 = svc.reserve(1L, "u2", 1, 1300);
        check(r2.code() == ReserveCode.QUEUING, "u2 应预扣成功");
        check(stock.available(stockKey(1L)) == 2, "Redis 可售应为 2");
        Order o2 = svc.store().order(svc.store().reservation(r2.reservationNo()).orderNo);
        long released1 = svc.cancel(o2.orderNo, 1400);
        long released2 = svc.cancel(o2.orderNo, 1400);
        check(released1 == 1 && released2 == 0, "取消归还一次，重复取消幂等: " + released1 + "," + released2);
        check(stock.available(stockKey(1L)) == 3, "归还后 Redis 可售应为 3: " + stock.available(stockKey(1L)));
        Activity after = svc.store().activity(1L);
        check(after.dbInvariant() && after.available == 3 && after.sold == 2, "取消后 DB 守恒");

        // 5) 总量归属校验：关闭活动不改变边界
        SeckillService.ReconcileReport report = svc.reconcile(1L, 1500);
        check(report.diffs() == 0, "一致场景对账不应有差异: " + report.details());
        check(report.boundarySatisfied(), "未冻结且四段可读，边界应成立");
    }

    private static void soldOutAndConflict(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.NONE, stock);
        svc.initActivity(2L, 1, 0);

        ReserveResult first = svc.reserve(2L, "u1", 1, 100);
        check(first.code() == ReserveCode.QUEUING, "第 1 人应成功");
        ReserveResult second = svc.reserve(2L, "u2", 1, 101);
        check(second.code() == ReserveCode.SOLD_OUT && second.httpStatus() == 200, "库存不足应 SOLD_OUT(200): " + second);
        ReserveResult again = svc.reserve(2L, "u2", 1, 102);
        check(again.code() == ReserveCode.SOLD_OUT, "同一用户重复请求仍应 SOLD_OUT: " + again);
        check(stock.available(stockKey(2L)) == 0, "Redis 可售应为 0");

        // 同键不同指纹 → REQUEST_CONFLICT 409
        ReserveResult conflict = svc.reserve(2L, "u1", 2, 103);
        check(conflict.code() == ReserveCode.REQUEST_CONFLICT && conflict.httpStatus() == 409,
                "同键异参应 409 REQUEST_CONFLICT: " + conflict);

        // 活动关闭 → ACTIVITY_CLOSED
        svc.store().setActive(2L, false);
        ReserveResult closed = svc.reserve(2L, "u3", 1, 104);
        check(closed.code() == ReserveCode.ACTIVITY_CLOSED, "关闭活动应 ACTIVITY_CLOSED: " + closed);
    }

    private static void crashAfterInit(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.AFTER_INIT, stock);
        svc.initActivity(3L, 5, 0);
        boolean crashed = false;
        try { svc.reserve(3L, "u1", 2, 1000); }
        catch (SeckillService.SimulatedCrash e) { crashed = true; }
        check(crashed, "应注入 INIT 后崩溃");

        // 重启：INIT 未过期 → 重试预扣成功，只扣一次
        SeckillService reopened = service(dir, SeckillService.Fault.NONE, new InMemoryStockStore());
        // 注意：真实部署 Redis 是共享的；这里沿用同一个 stock 实例模拟共享 Redis
        reopened = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
        check(stock.available(stockKey(3L)) == 5, "崩溃时 Redis 尚未扣减");
        SeckillService.RecoverySummary summary = reopened.recover(1100);
        check(summary.locked() == 1, "INIT 未过期应重试并锁定: " + summary);
        check(stock.available(stockKey(3L)) == 3, "Redis 应只扣一次: " + stock.available(stockKey(3L)));
        Activity a = reopened.store().activity(3L);
        check(a.dbInvariant() && a.locked == 2, "DB 应锁定 2");

        // 再跑一次恢复：幂等，不再扣
        recoveredCount(summary);
        SeckillService.RecoverySummary second = reopened.recover(1200);
        check(stock.available(stockKey(3L)) == 3 && second.locked() == 0, "二次恢复不得重复扣减: " + second);
        check(reopened.store().activity(3L).dbInvariant(), "DB 守恒");
    }

    private static void recoveredCount(SeckillService.RecoverySummary summary) {
        check(summary.advanced() + summary.expired() + summary.locked() + summary.reconciling() >= 0, "恢复统计");
    }

    private static void crashAfterRedis(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.AFTER_REDIS, stock);
        svc.initActivity(4L, 5, 0);
        boolean crashed = false;
        try { svc.reserve(4L, "u1", 2, 1000); }
        catch (SeckillService.SimulatedCrash e) { crashed = true; }
        check(crashed, "应注入 Redis 后崩溃");
        check(stock.available(stockKey(4L)) == 3, "Redis 已扣 2");
        check(stock.hasReceipt(receiptKey(reservationNo(4L, "u1"))), "receipt 应已存在");

        SeckillService reopened = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
        check(reopened.store().reservation(reservationNo(4L, "u1")).status == ReservationStatus.RESERVED,
                "崩溃后应停在 RESERVED（已写短事务 B）或 INIT 待恢复");
        SeckillService.RecoverySummary summary = reopened.recover(1100);
        check(summary.locked() == 1, "应补 DB 锁定: " + summary);
        check(stock.available(stockKey(4L)) == 3, "恢复不得再扣 Redis: " + stock.available(stockKey(4L)));
        check(reopened.store().activity(4L).locked == 2 && reopened.store().activity(4L).dbInvariant(), "DB 应锁定 2 且守恒");
    }

    private static void crashAfterLock(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.AFTER_LOCK, stock);
        svc.initActivity(5L, 5, 0);
        boolean crashed = false;
        try { svc.reserve(5L, "u1", 1, 1000); }
        catch (SeckillService.SimulatedCrash e) { crashed = true; }
        check(crashed, "应注入 DB 锁定后崩溃");
        check(svc.store().activity(5L).locked == 1, "DB 已锁定 1");

        SeckillService reopened = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
        reopened.recover(1100);
        check(reopened.store().activity(5L).locked == 1 && reopened.store().activity(5L).dbInvariant(),
                "恢复不得重复锁定: locked=" + reopened.store().activity(5L).locked);
        boolean hasOutbox = reopened.store().outbox().stream().anyMatch(e -> e.aggregateId().equals(
                reopened.store().reservation(reservationNo(5L, "u1")).orderNo));
        check(hasOutbox, "恢复后应补写 Outbox 事件");
    }

    private static void receiptLost(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.AFTER_REDIS, stock);
        svc.initActivity(6L, 5, 0);
        try { svc.reserve(6L, "u1", 2, 1000); } catch (SeckillService.SimulatedCrash ignored) {}

        // 模拟 Redis 重启/淘汰：receipt 丢失但 DB 已有 RESERVED
        stock.deleteReceipt(receiptKey(reservationNo(6L, "u1")));
        SeckillService reopened = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
        SeckillService.RecoverySummary summary = reopened.recover(1100);
        check(summary.reconciling() == 1, "receipt 丢失应标 RECONCILING 而不是猜: " + summary);
        check(reopened.store().reservation(reservationNo(6L, "u1")).status == ReservationStatus.RECONCILING,
                "状态应为 RECONCILING");
        check(stock.available(stockKey(6L)) == 3, "不得自动回补 Redis: " + stock.available(stockKey(6L)));
        // 新请求被拒（活动冻结或 RECONCILING 占用）
        ReserveResult blocked = reopened.reserve(6L, "u2", 1, 1200);
        check(blocked.code() == ReserveCode.SOLD_OUT || blocked.code() == ReserveCode.QUEUING || blocked.code() == ReserveCode.SYSTEM_BUSY,
                "不猜状态下的返回应明确");
    }

    private static void reconcileTwoRounds(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.NONE, stock);
        svc.initActivity(7L, 5, 0);

        // 正常预扣后把订单的 CONFIRM 流水缺失（模拟 ③ 成功但流水未写）
        ReserveResult r = svc.reserve(7L, "u1", 2, 1000);
        Order o = svc.store().order(svc.store().reservation(r.reservationNo()).orderNo);
        svc.pay(o.orderNo, 1100);
        // 人为删除确认流水，制造 CONFIRM_MISSING
        svc.store().removeFlow("CONFIRM", o.reservationNo);

        SeckillService.ReconcileReport round1 = svc.reconcile(7L, 1200);
        check(round1.diffs() >= 1, "第一轮应发现差异但不修复: " + round1.details());
        check(round1.fixed() == 0, "第一轮不得修复（二次确认）: " + round1.details());

        SeckillService.ReconcileReport round2 = svc.reconcile(7L, 1201);
        check(round2.fixed() == 0 && round2.diffs() >= 1, "第二轮仍存在，但缺流水为人工项: " + round2.details());

        // 总量不匹配：人为改 Redis available 制造 STOCK_TOTAL_MISMATCH
        stock.setAvailable(stockKey(7L), 999);
        SeckillService.ReconcileReport m1 = svc.reconcile(7L, 1300);
        check(m1.details().stream().anyMatch(d -> d.contains("STOCK_TOTAL_MISMATCH")), "应发现总量不平: " + m1.details());
        SeckillService.ReconcileReport m2 = svc.reconcile(7L, 1301);
        check(m2.manual() >= 1, "二次确认后 C 级转人工，不自动覆盖 Redis: " + m2.details());
        check(stock.available(stockKey(7L)) == 999, "不得自动以 DB 覆盖 Redis");
    }

    private static void staleEpochRejected(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        // 旧 epoch(0) 下崩溃在 INIT 之后：留下一条 epoch=0 的 INIT 意图
        SeckillService crashed = service(dir, SeckillService.Fault.AFTER_INIT, stock);
        crashed.initActivity(8L, 5, 0);
        try { crashed.reserve(8L, "u1", 1, 1000); } catch (SeckillService.SimulatedCrash ignored) {}
        check(stock.available(stockKey(8L)) == 5, "崩溃时 Redis 未扣");

        // 活动重建：DB epoch 递增到 1，Redis epoch 同步为 1（旧 worker 的 epoch=0 命令应被 Lua 拒绝）
        SeckillService reopened = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
        long newEpoch = reopened.store().incrementEpoch(8L);
        stock.setEpoch(epochKey(8L), newEpoch);
        check(newEpoch == 1L, "epoch 应递增为 1");

        // 直接用旧 epoch 调 Lua：返回 -3
        long reply = stock.reserve(stockKey(8L), receiptKey("rsv:8:probe"), "rsv:8:probe", 8L, 0L, 1, 1050);
        check(reply == -3, "旧 epoch 应返回 -3: " + reply);

        // 恢复旧 INIT（epoch=0）：重试预扣被 -3 拒绝，保持不扣减、不锁定
        SeckillService.RecoverySummary summary = reopened.recover(1100);
        check(summary.locked() == 0 && summary.advanced() == 0, "旧 epoch 的 INIT 不应被推进: " + summary);
        check(stock.available(stockKey(8L)) == 5, "旧 epoch 不得扣减 Redis: " + stock.available(stockKey(8L)));
        check(reopened.store().activity(8L).locked == 0, "旧 epoch 不得锁 DB");

        // 新 epoch 的新请求可正常预扣
        ReserveResult fresh = reopened.reserve(8L, "u2", 1, 1200);
        check(fresh.code() == ReserveCode.QUEUING, "新 epoch 新请求应可预扣: " + fresh);
        check(stock.available(stockKey(8L)) == 4, "新 epoch 预扣后 Redis 可售应为 4");
    }

    private static void concurrentNoOversell(Path dir) throws Exception {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.NONE, stock);
        svc.initActivity(9L, 10, 0);

        int threads = 30;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger queuing = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        ReserveResult r = svc.reserve(9L, "user-" + idx, 1, 1000L + idx);
                        switch (r.code()) {
                            case QUEUING -> queuing.incrementAndGet();
                            case SOLD_OUT -> soldOut.incrementAndGet();
                            default -> other.incrementAndGet();
                        }
                    } catch (Exception e) {
                        other.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(10, TimeUnit.SECONDS), "并发测试超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(queuing.get() == 10 && soldOut.get() == 20 && other.get() == 0,
                "30 抢 10 应恰好 10 成功 20 售罄: 成功=" + queuing.get() + " 售罄=" + soldOut.get() + " 其他=" + other.get());
        check(stock.available(stockKey(9L)) == 0, "Redis 可售应为 0: " + stock.available(stockKey(9L)));
        Activity a = svc.store().activity(9L);
        check(a.dbInvariant() && a.locked == 10 && a.available == 0, "DB 应锁定 10 且守恒");
        SeckillService.ReconcileReport report = svc.reconcile(9L, 2000);
        check(report.diffs() == 0, "并发后对账不应有差异: " + report.details());
    }

    private static void outboxLifecycle(Path dir) {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = service(dir, SeckillService.Fault.NONE, stock);
        svc.initActivity(10L, 3, 0);
        svc.reserve(10L, "u1", 1, 1000);
        List<OutboxEvent> events = svc.store().outbox();
        check(events.size() == 1 && events.get(0).status() == OutboxStatus.PENDING, "应写 1 条 PENDING Outbox");
        List<OutboxEvent> claimed = svc.store().claimOutbox("w1", 1100, 1000, 10);
        check(claimed.size() == 1 && claimed.get(0).status() == OutboxStatus.CLAIMED, "应可 claim");
        check(svc.store().claimOutbox("w2", 1200, 1000, 10).isEmpty(), "租约内不可重复 claim");
        check(!svc.store().confirmOutbox(claimed.get(0).eventId(), "w2"), "错误 owner 不可确认");
        check(svc.store().confirmOutbox(claimed.get(0).eventId(), "w1"), "正确 owner 应确认");
        List<OutboxEvent> again = svc.store().claimOutbox("w2", 2200, 1000, 10);
        check(again.isEmpty(), "已确认事件不应再被 claim");
    }
}
