package seckill;

import java.util.List;

import static seckill.SeckillModels.*;

/**
 * 两个 P0 问题的回归验证：
 * 1) 取消后 Redis 释放缺口：DB 已提交 CANCELLED + RELEASE 流水，但 Redis 归还前崩溃 → recover() 必须补归还；
 *    对账不能只凭 DB 流水就认为释放完成（releaseState 未到 REDIS_RELEASED 时登记 REDIS_RELEASE_PENDING）。
 * 2) 支付/取消与 Outbox 双写窗口：状态变更与事件必须在同一本地事务；重复调用幂等不重复写事件。
 *
 * 进程内运行（InMemoryStockStore + WAL 存储），门禁默认直接执行。
 */
public final class CancelOutboxConsistencyDemo {
    public static void main(String[] args) throws Exception {
        verifyRedisReleaseRecovery();
        verifyOutboxSingleTransaction();
        System.out.println("PASS seckill.CancelOutboxConsistencyDemo: redis release recovery, release state evidence, tx outbox");
    }

    /** 模拟「DB 已取消、Redis 归还前进程崩溃」：Redis 不可用导致归还失败，恢复后必须补还。 */
    private static void verifyRedisReleaseRecovery() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("seckill-release-");
        try {
            InMemoryStockStore stock = new InMemoryStockStore();
            SeckillService svc = new SeckillService(new SeckillStore(null), stock, SeckillService.Fault.NONE);
            svc.initActivity(1L, 5, 0L);
            ReserveResult r = svc.reserve(1L, "u1", 2, 1000);
            check(r.code() == ReserveCode.QUEUING, "预扣应成功: " + r);
            Order o = svc.store().order(svc.store().reservation(r.reservationNo()).orderNo);
            check(o != null && o.status == OrderStatus.WAIT_PAY, "订单应 WAIT_PAY");
            check(stock.available(stockKey(1L)) == 3, "Redis 预扣后可售 3: " + stock.available(stockKey(1L)));

            // 让 Redis 归还失败：用「只读失败」的 stock 包装，模拟 Redis 不可用（DB 侧照常提交）
            FailingReleaseStock failing = new FailingReleaseStock(stock);
            SeckillService crashing = new SeckillService(svc.store(), failing, SeckillService.Fault.NONE);
            long released = crashing.cancel(o.orderNo, 1100);
            check(released == -1, "Redis 归还失败应返回 -1: " + released);
            Order cancelled = crashing.store().order(o.orderNo);
            check(cancelled.status == OrderStatus.CANCELLED, "DB 订单应已 CANCELLED: " + cancelled.status);
            check(cancelled.releaseState == ReleaseState.REDIS_RELEASE_PENDING,
                    "释放状态应停在 REDIS_RELEASE_PENDING: " + cancelled.releaseState);
            check(stock.available(stockKey(1L)) == 3, "Redis 未归还，可售仍为 3: " + stock.available(stockKey(1L)));
            check(crashing.store().hasFlow("RELEASE", o.reservationNo), "DB RELEASE 流水已存在（不能据此认定 Redis 已还）");

            // 崩溃后重启：新进程 + Redis 恢复可用
            SeckillService recovered = new SeckillService(crashing.store(), stock, SeckillService.Fault.NONE);
            SeckillService.RecoverySummary summary = recovered.recover(1200);
            check(summary.released() == 1, "恢复应补归还 1 单: " + summary);
            check(stock.available(stockKey(1L)) == 5, "Redis 应补回 2 件: " + stock.available(stockKey(1L)));
            Order after = recovered.store().order(o.orderNo);
            check(after.releaseState == ReleaseState.REDIS_RELEASED, "释放状态应推进到 REDIS_RELEASED: " + after.releaseState);

            // 再跑一次恢复：幂等，不再归还
            SeckillService.RecoverySummary again = recovered.recover(1300);
            check(again.released() == 0 && stock.available(stockKey(1L)) == 5,
                    "二次恢复不得重复归还: " + again + " available=" + stock.available(stockKey(1L)));
            System.out.println("RELEASE-RECOVERY pending -> recovered, available 3 -> 5, idempotent");
        } finally {
            deleteDir(dir);
        }
    }

    /** 状态变更与 Outbox 同事务：支付/取消各自产生事件，重复调用不重复写。 */
    private static void verifyOutboxSingleTransaction() {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = new SeckillService(new SeckillStore(null), stock, SeckillService.Fault.NONE);
        svc.initActivity(2L, 5, 0L);
        ReserveResult r = svc.reserve(2L, "u2", 1, 1000);
        check(r.code() == ReserveCode.QUEUING, "预扣应成功");
        Order o = svc.store().order(svc.store().reservation(r.reservationNo()).orderNo);

        // 支付：同事务写 PAID + SEC_ORDER_PAID
        svc.pay(o.orderNo, 1100);
        List<OutboxEvent> events = svc.store().outbox();
        check(events.stream().anyMatch(e -> e.eventId().equals("evt:pay:" + o.orderNo)
                && e.eventType().equals("SEC_ORDER_PAID")), "支付应同时写 Outbox 事件: " + events);

        // 取消另一单：同事务写 CANCELLED + SEC_ORDER_CANCELLED
        ReserveResult r2 = svc.reserve(2L, "u3", 1, 1200);
        Order o2 = svc.store().order(svc.store().reservation(r2.reservationNo()).orderNo);
        svc.cancel(o2.orderNo, 1300);
        events = svc.store().outbox();
        check(events.stream().anyMatch(e -> e.eventId().equals("evt:cancel:" + o2.orderNo)
                && e.eventType().equals("SEC_ORDER_CANCELLED")), "取消应同时写 Outbox 事件: " + events);

        // 重复支付/取消：事件不重复写
        int before = events.size();
        svc.pay(o.orderNo, 1400);
        check(svc.store().outbox().size() == before, "重复支付不得重复写事件");
        svc.cancel(o2.orderNo, 1500);
        check(svc.store().outbox().size() == before, "重复取消不得重复写事件");
        System.out.println("OUTBOX-TX pay/cancel events written in same transaction, idempotent on replay");
    }

    /** 模拟 Redis 在归还阶段不可用（其余操作正常）。 */
    private static final class FailingReleaseStock implements StockStore {
        private final InMemoryStockStore delegate;
        FailingReleaseStock(InMemoryStockStore delegate) { this.delegate = delegate; }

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

    private static void deleteDir(java.nio.file.Path dir) {
        try {
            java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        } catch (java.io.IOException ignored) {}
    }
}
