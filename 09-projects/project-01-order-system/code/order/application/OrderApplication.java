package order.application;

import order.domain.OrderDomain.*;
import order.infrastructure.WalOrderStore;

import static order.domain.OrderDomain.check;
import static order.domain.OrderDomain.fingerprint;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 订单用例编排层 + Outbox 中继与幂等消费：
 * - 字段级校验与服务端金额计算；
 * - 独立幂等 claim + 恢复核查；
 * - 支付/取消并发竞争与 Outbox 至少一次投递。
 */
public final class OrderApplication {
    private static final long IDEMPOTENCY_LEASE_MS = 5_000L;
    private static final long OUTBOX_LEASE_MS = 3_000L;
    private static final int MAX_QUANTITY_PER_ORDER = 5;

    private final OrderStorePort store;

    public OrderApplication(OrderStorePort store) {
        this.store = store;
    }

    public PlaceOrderResult placeOrder(String userId, String requestId, String sku, int quantity, long nowMs) {
        requireUser(userId);
        List<FieldError> errors = new ArrayList<>();
        if (requestId == null || requestId.isBlank()) {
            errors.add(new FieldError("Idempotency-Key", "REQUIRED", "幂等键不能为空"));
        }
        if (sku == null || sku.isBlank()) {
            errors.add(new FieldError("sku", "REQUIRED", "sku 不能为空"));
        }
        if (quantity < 1 || quantity > MAX_QUANTITY_PER_ORDER) {
            errors.add(new FieldError("quantity", "RANGE", "数量必须在 1.." + MAX_QUANTITY_PER_ORDER));
        }
        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请求参数校验失败", errors);
        }

        String fp = fingerprint(userId, sku, quantity);
        String token = UUID.randomUUID().toString();
        ClaimDecision claim = store.claimIdempotency(userId, requestId, fp, token, nowMs, IDEMPOTENCY_LEASE_MS);
        return switch (claim.outcome()) {
            case REPLAY -> new PlaceOrderResult(claim.existingOrder(), true);
            case CONFLICT -> throw new BusinessException(ErrorCode.IDEMPOTENCY_CONFLICT, "幂等键相同但请求参数不一致");
            case IN_PROGRESS -> throw new BusinessException(ErrorCode.IN_PROGRESS, "相同请求正在处理中");
            case NEEDS_RECOVERY -> {
                String recovery = store.recoverIdempotency(userId, requestId, nowMs);
                if ("BACKFILLED".equals(recovery) || "ALREADY_SUCCEEDED".equals(recovery)) {
                    ClaimDecision replay = store.claimIdempotency(userId, requestId, fp, token, nowMs, IDEMPOTENCY_LEASE_MS);
                    yield new PlaceOrderResult(replay.existingOrder(), true);
                }
                if ("REEXECUTABLE".equals(recovery)) {
                    ClaimDecision reacquired = store.claimIdempotency(userId, requestId, fp, token, nowMs, IDEMPOTENCY_LEASE_MS);
                    if (reacquired.outcome() == ClaimOutcome.ACQUIRED) {
                        OrderRecord order = store.commitOrder(userId, requestId, token, sku, quantity, nowMs, false);
                        yield new PlaceOrderResult(order, false);
                    }
                }
                throw new BusinessException(ErrorCode.NEEDS_RECOVERY, "幂等记录处于恢复窗口: " + recovery);
            }
            case ACQUIRED -> {
                OrderRecord order = store.commitOrder(userId, requestId, token, sku, quantity, nowMs, false);
                yield new PlaceOrderResult(order, false);
            }
        };
    }

    public OrderRecord getOrder(String userId, String orderNo) {
        requireUser(userId);
        return store.getOrder(userId, orderNo);
    }

    public OrderRecord payOrder(String userId, String orderNo, long nowMs) {
        requireUser(userId);
        return store.payOrder(userId, orderNo, nowMs);
    }

    public OrderRecord cancelOrder(String userId, String orderNo, long nowMs) {
        requireUser(userId);
        return store.cancelOrder(userId, orderNo, nowMs);
    }

    public StockItem getSku(String sku) {
        return store.getSku(sku);
    }

    public List<String> reconcile() {
        return store.reconcile();
    }

    public record RelaySummary(int claimed, int deliveredFresh, int deliveredDuplicate, int confirmRejected) {}

    /**
     * Outbox 短事务中继：claim 一批 → 事务外投递到幂等消费端 → 短事务带 owner 条件确认。
     * 支持注入“投递成功但确认前宕机”故障以验证至少一次与幂等收敛。
     */
    public RelaySummary relayOutbox(String owner, long nowMs, int batchSize, boolean crashBeforeConfirmOnFirst) {
        List<OutboxEvent> batch = store.claimOutbox(owner, nowMs, OUTBOX_LEASE_MS, batchSize);
        int fresh = 0, duplicate = 0, confirmRejected = 0;
        for (int i = 0; i < batch.size(); i++) {
            OutboxEvent event = batch.get(i);
            boolean newlyApplied = store.consumeEventIdempotently(event.eventId(), event.orderNo(), event.eventType());
            if (newlyApplied) fresh++;
            else duplicate++;
            if (crashBeforeConfirmOnFirst && i == 0) {
                continue; // 模拟投递后、确认前宕机
            }
            if (!store.confirmOutbox(event.eventId(), owner)) confirmRejected++;
        }
        return new RelaySummary(batch.size(), fresh, duplicate, confirmRejected);
    }

    private static void requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少用户身份");
        }
    }

    public static void main(String[] args) throws Exception {
        // 1) 参数校验、越权、幂等回放与冲突
        OrderStorePort store = new WalOrderStore(null);
        store.seedSku("sku-a", 1200, 10);
        OrderApplication app = new OrderApplication(store);

        boolean badArgs = false;
        try {
            app.placeOrder("u1", "", "", 9, 100);
        } catch (BusinessException e) {
            badArgs = e.code == ErrorCode.VALIDATION_ERROR && e.errors.size() == 3;
        }
        check(badArgs, "非法参数应一次收集 3 个字段错误");

        PlaceOrderResult first = app.placeOrder("u1", "req-1", "sku-a", 2, 100);
        PlaceOrderResult replay = app.placeOrder("u1", "req-1", "sku-a", 2, 110);
        check(!first.replayed() && replay.replayed(), "重复请求应标记 replayed");
        check(first.order().orderNo().equals(replay.order().orderNo()), "重复请求应返回同一订单");
        check(first.order().totalAmountCents() == 2400, "金额应按服务端单价计算");

        boolean conflict = false;
        try {
            app.placeOrder("u1", "req-1", "sku-a", 3, 120);
        } catch (BusinessException e) {
            conflict = e.code == ErrorCode.IDEMPOTENCY_CONFLICT;
        }
        check(conflict, "同键不同参数必须冲突");

        boolean forbidden = false;
        try {
            app.getOrder("u2", first.order().orderNo());
        } catch (BusinessException e) {
            forbidden = e.code == ErrorCode.FORBIDDEN;
        }
        check(forbidden, "越权查询他人订单应拒绝");

        // 2) Outbox 故障注入：投递后确认前宕机 → 租约过期由新 worker 重投，旧 worker 确认失败，消费端幂等
        RelaySummary crashed = app.relayOutbox("w1", 200, 10, true);
        check(crashed.claimed() == 1 && crashed.deliveredFresh() == 1, "首次应投递成功但未确认");
        RelaySummary recovered = app.relayOutbox("w2", 4000, 10, false);
        check(recovered.claimed() == 1 && recovered.deliveredDuplicate() == 1 && recovered.confirmRejected() == 0,
                "租约过期后应重投且消费端幂等去重: " + recovered);
        check(!store.confirmOutbox("EVT-1", "w1"), "过期 worker w1 不得确认已由 w2 接管的事件");
        check(app.reconcile().isEmpty(), "Outbox 恢复后对账应无差异");

        // 3) 真实多线程并发：20 个线程同时抢 5 件库存（每人买 1 件）
        OrderStorePort concStore = new WalOrderStore(null);
        concStore.seedSku("hot-sku", 1000, 5);
        OrderApplication concApp = new OrderApplication(concStore);
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CyclicBarrier start = new CyclicBarrier(threads);
            CountDownLatch done = new CountDownLatch(threads);
            AtomicInteger okCount = new AtomicInteger();
            AtomicInteger outOfStockCount = new AtomicInteger();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        concApp.placeOrder("user-" + idx, "req-" + idx, "hot-sku", 1, 1000L + idx);
                        okCount.incrementAndGet();
                    } catch (BusinessException e) {
                        if (e.code == ErrorCode.INSUFFICIENT_STOCK) outOfStockCount.incrementAndGet();
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            check(done.await(5, TimeUnit.SECONDS), "并发抢购测试超时");
            check(okCount.get() == 5 && outOfStockCount.get() == 15,
                    "20 抢 5 应恰好 5 成功 15 库存不足: ok=" + okCount.get() + ", oos=" + outOfStockCount.get());
            check(concStore.getSku("hot-sku").available() == 0 && concStore.getSku("hot-sku").locked() == 5,
                    "并发后库存守恒错误");

            // 4) 支付 vs 取消并发竞争：仅允许一个赢家
            OrderStorePort raceStore = new WalOrderStore(null);
            raceStore.seedSku("race-sku", 500, 3);
            OrderApplication raceApp = new OrderApplication(raceStore);
            String raceOrderNo = raceApp.placeOrder("buyer-1", "req-race", "race-sku", 2, 2000).order().orderNo();

            CyclicBarrier raceBarrier = new CyclicBarrier(2);
            CountDownLatch raceDone = new CountDownLatch(2);
            AtomicInteger winners = new AtomicInteger();
            AtomicInteger conflicts = new AtomicInteger();
            pool.submit(() -> {
                try {
                    raceBarrier.await(5, TimeUnit.SECONDS);
                    raceApp.payOrder("buyer-1", raceOrderNo, 2001);
                    winners.incrementAndGet();
                } catch (BusinessException e) {
                    if (e.code == ErrorCode.STATE_CONFLICT) conflicts.incrementAndGet();
                } catch (Exception ignored) {
                } finally {
                    raceDone.countDown();
                }
            });
            pool.submit(() -> {
                try {
                    raceBarrier.await(5, TimeUnit.SECONDS);
                    raceApp.cancelOrder("buyer-1", raceOrderNo, 2001);
                    winners.incrementAndGet();
                } catch (BusinessException e) {
                    if (e.code == ErrorCode.STATE_CONFLICT) conflicts.incrementAndGet();
                } catch (Exception ignored) {
                } finally {
                    raceDone.countDown();
                }
            });
            check(raceDone.await(5, TimeUnit.SECONDS), "支付取消竞争测试超时");
            check(winners.get() == 1 && conflicts.get() == 1,
                    "支付取消竞争只能 1 赢 1 冲突: win=" + winners.get() + ", conflict=" + conflicts.get());
            check(raceApp.reconcile().isEmpty(), "竞争结束后对账应无差异: " + raceApp.reconcile());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }

        System.out.println("PASS order.application.OrderApplication: validation, idempotency, outbox crash recovery, concurrency race, pay/cancel");
    }
}
