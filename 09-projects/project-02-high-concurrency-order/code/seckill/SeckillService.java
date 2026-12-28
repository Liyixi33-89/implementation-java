package seckill;

import java.util.ArrayList;
import java.util.List;

import static seckill.SeckillModels.*;

/**
 * 秒杀预扣服务：意图优先协议（docs/03 §3.3）+ 崩溃恢复矩阵 + 六步对账（§5.4）。
 *
 * 主链路：短事务 A 落 INIT → Redis Lua 原子预扣 → 短事务 B 置 RESERVED → DB 锁定建单 → Outbox 事件。
 * Redis 与 DB 不是事务：中间态靠 意图 + 状态机 + receipt + epoch 识别与修复。
 */
public final class SeckillService {
    public enum Fault { NONE, AFTER_INIT, AFTER_REDIS, AFTER_LOCK }

    private final SeckillStorePort store;
    private final StockStore stock;
    private final Fault fault;
    private long scanSeq;

    public SeckillService(SeckillStorePort store, StockStore stock, Fault fault) {
        this.store = store;
        this.stock = stock;
        this.fault = fault == null ? Fault.NONE : fault;
    }

    public SeckillStorePort store() { return store; }
    public StockStore stock() { return stock; }

    public void initActivity(long activityId, int total, long epoch) {
        store.createActivity(activityId, total, epoch);
        stock.setEpoch(epochKey(activityId), epoch);
        stock.setAvailable(stockKey(activityId), total);
    }

    /** 主入口：用户发起秒杀。 */
    public ReserveResult reserve(long activityId, String userId, int quantity, long nowMs) {
        if (userId == null || userId.isBlank() || quantity <= 0 || quantity > 5) {
            return new ReserveResult(ReserveCode.REQUEST_CONFLICT, 409, null);
        }
        Activity activity = store.activity(activityId);
        if (activity == null || !activity.active) {
            return new ReserveResult(ReserveCode.ACTIVITY_CLOSED, 200, null);
        }
        if (activity.rebuilding) {
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, null); // 重建窗口拒绝所有写入
        }
        if (activity.frozen) {
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, null);
        }

        String hash = fingerprint(activityId, userId, quantity);
        Reservation reservation;
        synchronized (store.lock()) {
            reservation = store.findOrInitReservation(activityId, userId, quantity, hash, activity.epoch, nowMs + 60_000);
        }
        if (reservation == null) {
            return new ReserveResult(ReserveCode.REQUEST_CONFLICT, 409, null); // 同键异参
        }
        if (reservation.status == ReservationStatus.CONFIRMED || reservation.status == ReservationStatus.RESERVED) {
            return new ReserveResult(ReserveCode.ALREADY_JOINED, 200, reservation.reservationNo);
        }
        if (reservation.status == ReservationStatus.SOLD_OUT) {
            return new ReserveResult(ReserveCode.SOLD_OUT, 200, reservation.reservationNo);
        }
        if (reservation.status == ReservationStatus.EXPIRED || reservation.status == ReservationStatus.ROLLED_BACK) {
            return new ReserveResult(ReserveCode.ACTIVITY_CLOSED, 200, reservation.reservationNo);
        }
        if (reservation.status == ReservationStatus.RECONCILING) {
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, reservation.reservationNo);
        }

        // INIT：继续执行 ③④
        return continueFromInit(reservation, nowMs);
    }

    /** 从 INIT 推进：Redis 预扣 → RESERVED → DB 锁定 → Outbox。可被崩溃恢复/扫描复用。 */
    private ReserveResult continueFromInit(Reservation reservation, long nowMs) {
        long activityId = reservation.activityId;
        if (fault == Fault.AFTER_INIT) {
            // 已落 INIT 但未执行 Redis（注入点：直接抛出让上层感知中断）
            throw new SimulatedCrash("crash after INIT");
        }
        long result;
        try {
            result = stock.reserve(stockKey(activityId), receiptKey(reservation.reservationNo),
                    reservation.reservationNo, activityId, reservation.epoch, reservation.quantity, nowMs);
        } catch (RuntimeException unavailable) {
            // Redis 不可达：保持 INIT，不猜测失败；系统繁忙
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, reservation.reservationNo);
        }
        if (result == -3 || result == -2) {
            // 旧 epoch / 活动未初始化：不能直接判死，留给对账/重建
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, reservation.reservationNo);
        }
        if (result == -1) {
            store.transition(reservation.reservationNo, ReservationStatus.INIT, ReservationStatus.SOLD_OUT, null);
            return new ReserveResult(ReserveCode.SOLD_OUT, 200, reservation.reservationNo);
        }
        // result >= 0 或 2（receipt 已存在，幂等）
        String receipt = reservation.reservationNo + ":" + reservation.quantity + ":" + reservation.epoch;
        store.transition(reservation.reservationNo, ReservationStatus.INIT, ReservationStatus.RESERVED, receipt);
        if (fault == Fault.AFTER_REDIS) throw new SimulatedCrash("crash after Redis reserve");
        return lockAndPublish(reservation, nowMs);
    }

    /** 短事务 B 之后：DB 锁定 + 建单 + Outbox。可被恢复复用（幂等）。 */
    private ReserveResult lockAndPublish(Reservation reservation, long nowMs) {
        Activity activity = store.activity(reservation.activityId);
        if (activity.frozen) {
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, reservation.reservationNo);
        }
        String orderNo;
        try {
            orderNo = store.lockInDb(reservation.reservationNo, nowMs);
        } catch (RuntimeException insufficient) {
            // DB 可用不足：不静默释放 Redis（需对账判定），标 RECONCILING 由对账处理
            store.transition(reservation.reservationNo, ReservationStatus.RESERVED, ReservationStatus.RECONCILING, reservation.receipt);
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, reservation.reservationNo);
        }
        if (fault == Fault.AFTER_LOCK) throw new SimulatedCrash("crash after DB lock");
        store.addOutbox("evt:" + reservation.reservationNo, orderNo, "SEC_ORDER_CREATED", 1);
        return new ReserveResult(ReserveCode.QUEUING, 200, reservation.reservationNo);
    }

    /**
     * 支付：订单 WAIT_PAY → PAID（DB locked→sold，Redis 不动）。
     * 状态变更与支付事件 Outbox 在同一本地事务内提交，消除「状态已提交、事件缺失」的双写窗口。
     */
    public boolean pay(String orderNo, long nowMs) {
        synchronized (store.lock()) {
            store.payWithEvent(orderNo, nowMs, "evt:pay:" + orderNo, "SEC_ORDER_PAID", 2);
        }
        return true;
    }

    /**
     * 取消：订单 WAIT_PAY → CANCELLED + 取消事件 Outbox 同事务提交 + releaseState=DB_RELEASE_COMMITTED；
     * 之后归还 Redis（release receipt 按 orderNo 幂等），成功才推进到 REDIS_RELEASED。
     * Redis 归还失败时状态停在 DB_RELEASE_COMMITTED，由 recover()/reconcile() 幂等重试，
     * 不会因为「DB 流水已写」就误判 Redis 已归还。
     */
    public long cancel(String orderNo, long nowMs) {
        Order order = store.order(orderNo);
        if (order == null) throw new IllegalStateException("订单不存在: " + orderNo);
        synchronized (store.lock()) {
            store.cancelWithEvent(orderNo, nowMs, "evt:cancel:" + orderNo, "SEC_ORDER_CANCELLED", 2);
        }
        return releaseToRedis(order, nowMs);
    }

    /** Redis 归还一步：幂等，成功推进 releaseState=REDIS_RELEASED；失败标记 REDIS_RELEASE_PENDING 并返回 -1。 */
    private long releaseToRedis(Order order, long nowMs) {
        try {
            long released = stock.release(stockKey(order.activityId),
                    releaseReceiptKey(order.activityId, order.orderNo), order.orderNo, order.quantity, nowMs);
            store.markReleaseState(order.orderNo, ReleaseState.REDIS_RELEASED);
            return released;
        } catch (RuntimeException redisDown) {
            // 跨系统失败：只记录待重试，不假装完成
            try { store.markReleaseState(order.orderNo, ReleaseState.REDIS_RELEASE_PENDING); }
            catch (RuntimeException ignored) { }
            return -1;
        }
    }

    /** 是否有待完成的 Redis 归还（已取消但 releaseState 未到 REDIS_RELEASED）。 */
    public boolean redisReleasePending(Order order) {
        return order.status == OrderStatus.CANCELLED && order.releaseState != ReleaseState.REDIS_RELEASED;
    }

    public record RecoverySummary(int advanced, int expired, int locked, int reconciling, int released) {}

    /**
     * 扫描恢复（§3.3 崩溃恢复矩阵）：
     * - INIT 且无 receipt：未过期 → 重试预扣；已过期 → 标 EXPIRED（Redis 未扣，无需归还）
     * - INIT 且有 receipt：推进为 RESERVED 并补锁定（不重复扣减）
     * - INIT/RESERVED 但 receipt 丢失（Redis 重启/淘汰）：标 RECONCILING，不猜
     * - RESERVED 未锁定：补 DB 锁定（幂等）
     * - WAIT_PAY 超时：取消并归还 Redis（release receipt 幂等）
     */
    public RecoverySummary recover(long nowMs) {
        int advanced = 0, expired = 0, locked = 0, reconciling = 0;
        for (Reservation r : store.reservations()) {
            boolean hasReceipt;
            try {
                hasReceipt = stock.hasReceipt(receiptKey(r.reservationNo));
            } catch (RuntimeException redisDown) {
                continue; // Redis 不可达：本轮不判定
            }
            switch (r.status) {
                case INIT -> {
                    if (hasReceipt) {
                        store.transition(r.reservationNo, ReservationStatus.INIT, ReservationStatus.RESERVED,
                                r.reservationNo + ":" + r.quantity + ":" + r.epoch);
                        advanced++;
                        if (r.expireAtMs > nowMs) {
                            lockSafely(r, nowMs);
                            locked++;
                        }
                    } else if (r.expireAtMs <= nowMs) {
                        store.transition(r.reservationNo, ReservationStatus.INIT, ReservationStatus.EXPIRED, null);
                        expired++;
                    } else {
                        // 未过期：重试预扣（幂等）
                        ReserveResult retry = continueFromInitQuietly(r, nowMs);
                        if (retry.code() == ReserveCode.QUEUING) locked++;
                    }
                }
                case RESERVED -> {
                    if (!hasReceipt) {
                        // receipt 丢失：无法证明 Redis 是否扣减 → RECONCILING，不自动归还
                        store.transition(r.reservationNo, ReservationStatus.RESERVED, ReservationStatus.RECONCILING, r.receipt);
                        reconciling++;
                    } else {
                        lockSafely(r, nowMs);
                        locked++;
                    }
                }
                case CONFIRMED -> {
                    // 崩溃发生在建单后、发事件前：只有缺失 Outbox 才补写并计数（幂等）
                    boolean hasEvent = store.outbox().stream()
                            .anyMatch(e -> e.eventId().equals("evt:" + r.reservationNo));
                    if (hasReceipt && !hasEvent) {
                        lockSafely(r, nowMs);
                        locked++;
                    }
                }
                default -> { }
            }
        }
        int released = 0;
        for (Order o : store.orders()) {
            if (o.status == OrderStatus.WAIT_PAY && o.expireAtMs <= nowMs) {
                try {
                    synchronized (store.lock()) {
                        store.cancelWithEvent(o.orderNo, nowMs, "evt:cancel:" + o.orderNo, "SEC_ORDER_CANCELLED", 2);
                    }
                    releaseToRedis(o, nowMs);
                } catch (RuntimeException ignored) {
                    // 下一轮再试；对账会登记 RELEASE_MISSING
                }
            } else if (redisReleasePending(o)) {
                // 已取消但 Redis 归还未完成（DB 已提交后进程崩溃 / Redis 当时不可用）→ 用稳定 release id 幂等重试
                long r = releaseToRedis(o, nowMs);
                if (r > 0) released++; // 只有实际归还才计数；r==0 表示 release receipt 已存在（幂等无操作）
            }
        }
        return new RecoverySummary(advanced, expired, locked, reconciling, released);
    }

    private ReserveResult continueFromInitQuietly(Reservation r, long nowMs) {
        try {
            return continueFromInit(r, nowMs);
        } catch (SimulatedCrash ignored) {
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, r.reservationNo);
        } catch (RuntimeException e) {
            return new ReserveResult(ReserveCode.SYSTEM_BUSY, 503, r.reservationNo);
        }
    }

    private void lockSafely(Reservation r, long nowMs) {
        try {
            lockAndPublish(r, nowMs);
        } catch (RuntimeException ignored) {
            // 失败留给下一轮或对账
        }
    }

    // ---- Redis 重建（docs/03 §10.5：epoch/fencing 八步） ----

    public record RebuildResult(boolean success, String reason, long newEpoch, int redisAvailableBefore, int redisAvailableAfter) {}

    /**
     * 冻结收敛重建：
     * ① 置 REBUILDING + epoch+1（旧 epoch 的 Lua/状态迁移/补偿全部被拒）
     * ② 停止/隔离生产与消费（本切片以 rebuilding 时拒绝写入表达）
     * ③ 等待旧 epoch 在途收敛（以"无 INIT/RESERVED 新代次在途"判断，不用 sleep）
     * ④ 读取一致性快照（total / db_locked / db_sold / reserved）
     * ⑤ redis_available = total - db_locked - db_sold - reserved；< 0 停止重建转人工
     * ⑥ 以新 epoch 写入 Redis 库存 key + epoch key
     * ⑦ 冻结边界内校验归属等式；不成立则不覆盖，告警人工
     * ⑧ 恢复 ACTIVE
     */
    public RebuildResult rebuildRedis(long activityId, long nowMs) {
        Activity activity = store.activity(activityId);
        if (activity == null) throw new IllegalStateException("活动不存在: " + activityId);
        long newEpoch = store.beginRebuild(activityId);
        stock.setEpoch(epochKey(activityId), newEpoch);

        // ③ 在途收敛：新代次下不应有 INIT/RESERVED 待收敛项；有则等待/失败
        int inFlight = 0;
        for (Reservation r : store.reservations()) {
            if (r.activityId != activityId) continue;
            if (r.status == ReservationStatus.INIT || r.status == ReservationStatus.RESERVED) inFlight++;
        }
        if (inFlight > 0) {
            return new RebuildResult(false, "IN_FLIGHT_NOT_CONVERGED", newEpoch, -1, -1);
        }

        // ④ 一致性快照（冻结边界内读取）
        int total = activity.total;
        int dbLocked = activity.locked;
        int dbSold = activity.sold;
        int reserved = 0;
        for (Reservation r : store.reservations()) {
            if (r.activityId == activityId && r.status == ReservationStatus.RESERVED) reserved += r.quantity;
        }
        int before = stock.available(stockKey(activityId)) == null ? -1 : stock.available(stockKey(activityId)).intValue();

        // ⑤ 计算可售；< 0 停止重建（绝不能设成 0）
        int computed = total - dbLocked - dbSold - reserved;
        if (computed < 0) {
            return new RebuildResult(false, "NEGATIVE_AVAILABLE:" + computed, newEpoch, before, before);
        }

        // ⑥ 新 epoch 写入 Redis
        stock.setAvailable(stockKey(activityId), computed);

        // ⑦ 冻结边界内校验归属等式
        Long afterObj = stock.available(stockKey(activityId));
        int after = afterObj == null ? -1 : afterObj.intValue();
        if (total != after + reserved + dbLocked + dbSold) {
            return new RebuildResult(false, "EQUATION_MISMATCH", newEpoch, before, after);
        }

        // ⑧ 恢复 ACTIVE（新 epoch 生效）
        store.finishRebuild(activityId);
        return new RebuildResult(true, "OK", newEpoch, before, after);
    }

    // ---- 对账（§5.4 六步 + 二次确认） ----

    public record ReconcileReport(boolean boundarySatisfied, int total, int redisAvailable, int reserved,
                                  int dbLocked, int dbSold, int diffs, int fixed, int manual, List<String> details) {}

    /**
     * 业务级逐笔对账：先确认边界（冻结/无在途/读水位），再做逐笔核对；
     * 首次发现只登记（status=0）不修复；第二轮仍存在才按分级执行幂等修复；C 级仅登记人工。
     */
    public ReconcileReport reconcile(long activityId, long nowMs) {
        Activity a = store.activity(activityId);
        if (a == null) throw new IllegalStateException("活动不存在: " + activityId);
        long watermark = nowMs;
        Long redisAvailableObj = stock.available(stockKey(activityId));
        int redisAvailable = redisAvailableObj == null ? -1 : redisAvailableObj.intValue();

        List<String> details = new ArrayList<>();
        int diffs = 0, fixed = 0, manual = 0;

        // 边界：未冻结且四段可读 → 才允许做总量判定
        boolean boundarySatisfied = !a.frozen && redisAvailable >= 0;
        int reservedSum = 0;
        for (Reservation r : store.reservations()) {
            if (r.activityId == activityId && (r.status == ReservationStatus.INIT || r.status == ReservationStatus.RESERVED)) {
                if (r.status == ReservationStatus.RESERVED) reservedSum += r.quantity;
            }
        }
        int total = redisAvailable + reservedSum + a.locked + a.sold;
        if (boundarySatisfied && total != a.total) {
            ReconcileEntry entry = store.recordDiff(DiffType.STOCK_TOTAL_MISMATCH, "activity:" + activityId,
                    String.valueOf(a.total), String.valueOf(total), watermark, nowMs);
            diffs++;
            details.add("STOCK_TOTAL_MISMATCH expect=" + a.total + " actual=" + total + " rounds=" + entry.rounds());
            if (entry.rounds() >= 2) {
                manual++; // C 级：人工，绝不自动以 DB 覆盖 Redis
                details.add("manual-required: STOCK_TOTAL_MISMATCH 不自动修复");
            }
        } else {
            store.clearDiff(DiffType.STOCK_TOTAL_MISMATCH, "activity:" + activityId);
        }

        for (Reservation r : store.reservations()) {
            if (r.activityId != activityId) continue;
            boolean timeoutUnconfirmed = (r.status == ReservationStatus.INIT || r.status == ReservationStatus.RESERVED)
                    && r.expireAtMs < nowMs;
            if (timeoutUnconfirmed) {
                ReconcileEntry entry = store.recordDiff(DiffType.RESERVATION_TIMEOUT, r.reservationNo,
                        "CONFIRMED", r.status.name(), watermark, nowMs);
                diffs++;
                details.add("RESERVATION_TIMEOUT " + r.reservationNo + " status=" + r.status + " rounds=" + entry.rounds());
                if (entry.rounds() >= 2) {
                    boolean hasReceipt = stock.hasReceipt(receiptKey(r.reservationNo));
                    if (r.status == ReservationStatus.RESERVED && hasReceipt) {
                        // 幂等归还（release receipt 按 reservationNo 用同一动作号）
                        stock.release(stockKey(activityId), releaseReceiptKey(activityId, r.reservationNo), r.reservationNo, r.quantity, nowMs);
                        store.transition(r.reservationNo, ReservationStatus.RESERVED, ReservationStatus.ROLLED_BACK, r.receipt);
                        store.clearDiff(DiffType.RESERVATION_TIMEOUT, r.reservationNo);
                        fixed++;
                        details.add("fixed: RESERVATION_TIMEOUT " + r.reservationNo);
                    } else if (r.status == ReservationStatus.INIT && !hasReceipt) {
                        store.transition(r.reservationNo, ReservationStatus.INIT, ReservationStatus.EXPIRED, null);
                        store.clearDiff(DiffType.RESERVATION_TIMEOUT, r.reservationNo);
                        fixed++;
                        details.add("fixed: INIT expired (无 Redis 扣减，无需归还) " + r.reservationNo);
                    } else {
                        store.transition(r.reservationNo, r.status, ReservationStatus.RECONCILING, r.receipt);
                        manual++;
                        details.add("manual: receipt 缺失或状态不明 " + r.reservationNo);
                    }
                }
            } else {
                store.clearDiff(DiffType.RESERVATION_TIMEOUT, r.reservationNo);
            }
        }

        for (Order o : store.orders()) {
            if (o.activityId != activityId) continue;
            Reservation r = store.reservation(o.reservationNo);
            if (r == null) {
                ReconcileEntry entry = store.recordDiff(DiffType.ORDER_MISSING, o.orderNo, "reservation", "missing", watermark, nowMs);
                diffs++;
                details.add("ORDER_MISSING " + o.orderNo + " rounds=" + entry.rounds());
                if (entry.rounds() >= 2) {
                    manual++; // 无法凭汇总判定归属，转人工
                }
            }
            if (o.status == OrderStatus.PAID && !store.hasFlow("CONFIRM", o.reservationNo)) {
                ReconcileEntry entry = store.recordDiff(DiffType.CONFIRM_MISSING, o.orderNo, "CONFIRM", "missing", watermark, nowMs);
                diffs++;
                details.add("CONFIRM_MISSING " + o.orderNo + " rounds=" + entry.rounds());
                if (entry.rounds() >= 2) { manual++; }
            } else {
                store.clearDiff(DiffType.CONFIRM_MISSING, o.orderNo);
            }
            if (o.status == OrderStatus.CANCELLED && !store.hasFlow("RELEASE", o.reservationNo)) {
                ReconcileEntry entry = store.recordDiff(DiffType.RELEASE_MISSING, o.orderNo, "RELEASE", "missing", watermark, nowMs);
                diffs++;
                details.add("RELEASE_MISSING " + o.orderNo + " rounds=" + entry.rounds());
                if (entry.rounds() >= 2) { manual++; }
            } else {
                store.clearDiff(DiffType.RELEASE_MISSING, o.orderNo);
            }
            // 跨系统释放证据：DB 流水只证明 DB 侧已释放，不代表 Redis 已归还
            if (o.status == OrderStatus.CANCELLED && o.releaseState != ReleaseState.REDIS_RELEASED) {
                ReconcileEntry entry = store.recordDiff(DiffType.REDIS_RELEASE_PENDING, o.orderNo,
                        "REDIS_RELEASED", o.releaseState.name(), watermark, nowMs);
                diffs++;
                details.add("REDIS_RELEASE_PENDING " + o.orderNo + " state=" + o.releaseState
                        + " rounds=" + entry.rounds());
                // 两轮确认后自动幂等重试归还（Redis 仍不可用则保持挂起，不伪造完成）
                if (entry.rounds() >= 2) {
                    long releasedNow = releaseToRedis(o, nowMs);
                    Order fresh = store.order(o.orderNo); // MySQL 适配器返回的是快照对象，必须回读状态
                    boolean done = fresh != null && fresh.releaseState == ReleaseState.REDIS_RELEASED;
                    if (releasedNow >= 0 && done) {
                        store.clearDiff(DiffType.REDIS_RELEASE_PENDING, o.orderNo);
                        fixed++;
                        details.add("fixed: REDIS_RELEASE_PENDING " + o.orderNo + " released=" + releasedNow);
                    } else {
                        manual++;
                        details.add("manual: REDIS_RELEASE_PENDING " + o.orderNo + " redis 仍不可用/未确认");
                    }
                }
            } else {
                store.clearDiff(DiffType.REDIS_RELEASE_PENDING, o.orderNo);
            }
        }

        details.add("watermark=" + watermark + " boundary=" + boundarySatisfied);
        return new ReconcileReport(boundarySatisfied, a.total, redisAvailable, reservedSum, a.locked, a.sold,
                diffs, fixed, manual, details);
    }

    /** 模拟崩溃异常（仅测试注入）。 */
    public static final class SimulatedCrash extends RuntimeException {
        public SimulatedCrash(String message) { super(message); }
    }

    public static void main(String[] args) throws java.io.IOException {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("seckill-service-");
        try {
            InMemoryStockStore stock = new InMemoryStockStore();
            SeckillService svc = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, Fault.NONE);
            svc.initActivity(1L, 2, 0L);
            ReserveResult ok = svc.reserve(1L, "u1", 1, 1000L);
            if (ok.code() != ReserveCode.QUEUING) throw new AssertionError("正常预扣应 QUEUING: " + ok);
            ReserveResult again = svc.reserve(1L, "u1", 1, 1100L);
            if (again.code() != ReserveCode.ALREADY_JOINED) throw new AssertionError("重复请求应 ALREADY_JOINED");
            ReserveResult out = svc.reserve(1L, "u2", 2, 1200L);
            if (out.code() != ReserveCode.SOLD_OUT) throw new AssertionError("库存不足应 SOLD_OUT: " + out);
            Reservation r = svc.store().reservation(ok.reservationNo());
            svc.pay(r.orderNo, 1300L);
            if (svc.store().activity(1L).sold != 1) throw new AssertionError("支付后 sold 应为 1");
            ReconcileReport report = svc.reconcile(1L, 1400L);
            if (report.diffs() != 0) throw new AssertionError("对账应无差异: " + report.details());
            System.out.println("PASS seckill.SeckillService: reserve, replay, sold-out, pay, reconcile");
        } finally {
            java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        }
    }
}
