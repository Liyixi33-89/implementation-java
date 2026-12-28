package seckill;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 项目二秒杀预扣切片模型（对应 docs/03 §3.3 意图优先协议 与 local-reservation-recovery.md）。
 */
public final class SeckillModels {
    private SeckillModels() {}

    /** 预扣状态机（§3.3）：INIT → RESERVED → CONFIRMED；或 SOLD_OUT/EXPIRED/ROLLED_BACK/RECONCILING。 */
    public enum ReservationStatus { INIT, RESERVED, CONFIRMED, SOLD_OUT, ROLLED_BACK, EXPIRED, RECONCILING }

    public enum OrderStatus { WAIT_PAY, PAID, CANCELLED }

    /**
     * 跨系统释放状态（DB 事务内先落库，Redis 归还后再推进）：
     * NONE → DB_RELEASE_COMMITTED（DB 已取消并记流水）→ REDIS_RELEASE_PENDING（Redis 归还失败待重试）
     * → REDIS_RELEASED（Redis 归还完成）。恢复/对账只认状态，不凭 DB 流水推断 Redis 已完成。
     */
    public enum ReleaseState { NONE, DB_RELEASE_COMMITTED, REDIS_RELEASE_PENDING, REDIS_RELEASED }

    /** 对外返回语义（§4.3）。 */
    public enum ReserveCode { QUEUING, SOLD_OUT, ALREADY_JOINED, REQUEST_CONFLICT, ACTIVITY_CLOSED, RATE_LIMITED, SYSTEM_BUSY }

    public record ReserveResult(ReserveCode code, int httpStatus, String reservationNo) {}

    public static final class Reservation {
        public final String reservationNo;
        public final long activityId;
        public final String userId;
        public final int quantity;
        public final String requestHash;
        public ReservationStatus status;
        public long epoch;
        public String orderNo;
        public String receipt;
        public final long expireAtMs;

        public Reservation(String reservationNo, long activityId, String userId, int quantity, String requestHash,
                           long epoch, long expireAtMs) {
            this.reservationNo = reservationNo;
            this.activityId = activityId;
            this.userId = userId;
            this.quantity = quantity;
            this.requestHash = requestHash;
            this.epoch = epoch;
            this.expireAtMs = expireAtMs;
            this.status = ReservationStatus.INIT;
        }
    }

    public static final class Activity {
        public final long activityId;
        public final int total;
        public int available;
        public int locked;
        public int sold;
        public long epoch;
        public boolean frozen;
        public boolean rebuilding;
        public boolean active;

        public Activity(long activityId, int total, long epoch) {
            this.activityId = activityId;
            this.total = total;
            this.available = total;
            this.locked = 0;
            this.sold = 0;
            this.epoch = epoch;
            this.active = true;
        }

        public boolean dbInvariant() {
            return available >= 0 && locked >= 0 && sold >= 0 && available + locked + sold == total;
        }
    }

    public static final class Order {
        public final String orderNo;
        public final String reservationNo;
        public final long activityId;
        public final String userId;
        public final int quantity;
        public final long expireAtMs;
        public OrderStatus status;
        public int version;
        /** Redis 归还归属状态：跨系统恢复依据（不能只看 DB 流水）。 */
        public ReleaseState releaseState = ReleaseState.NONE;

        public Order(String orderNo, String reservationNo, long activityId, String userId, int quantity, long expireAtMs) {
            this.orderNo = orderNo;
            this.reservationNo = reservationNo;
            this.activityId = activityId;
            this.userId = userId;
            this.quantity = quantity;
            this.expireAtMs = expireAtMs;
            this.status = OrderStatus.WAIT_PAY;
            this.version = 1;
        }
    }

    /** 库存流水：唯一键 (type, bizNo)。 */
    public record Flow(String type, String bizNo, long activityId, int quantity,
                       int deltaAvailable, int deltaLocked, int deltaSold, long atMs) {}

    public enum OutboxStatus { PENDING, CLAIMED, PUBLISHED, FAILED }

    public record OutboxEvent(String eventId, String aggregateId, String eventType, int aggregateVersion,
                              OutboxStatus status, String owner, long leaseUntilMs, int retryCount) {}

    public record ReconcileEntry(String diffType, String bizKey, int rounds, int status, String expect, String actual,
                                 long watermark, long firstSeenAtMs) {}

    public enum DiffType { RESERVATION_TIMEOUT, ORDER_MISSING, CONFIRM_MISSING, RELEASE_MISSING,
        /** 订单已 CANCELLED 且 DB 流水已写，但 Redis 归还状态未到 REDIS_RELEASED（跨系统释放挂起）。 */
        REDIS_RELEASE_PENDING,
        STOCK_TOTAL_MISMATCH }

    /**
     * Redis 预扣适配器端口：返回码与 docs/03 §3.6 Lua 保持一致：
     *   >= 0  : 预扣成功，值为剩余可售量
     *   2     : 该 reservationNo 已有 receipt（幂等已处理）
     *   -1    : 库存不足
     *   -2    : 活动未初始化（key 不存在）
     *   -3    : epoch 不匹配（旧 worker 命令）
     * 归还：1 = 本次实际归还；0 = 已有 release receipt（幂等）
     */
    public interface StockStore {
        long reserve(String stockKey, String receiptKey, String reservationNo, long activityId, long epoch,
                     int quantity, long nowMs);

        long release(String stockKey, String releaseReceiptKey, String orderNo, int quantity, long nowMs);

        Long available(String stockKey);

        long epoch(String epochKey);

        void setEpoch(String epochKey, long epoch);

        void setAvailable(String stockKey, int available);

        boolean hasReceipt(String receiptKey);

        void deleteReceipt(String receiptKey);
    }

    public static String fingerprint(long activityId, String userId, int quantity) {
        String raw = activityId + "|" + userId + "|" + quantity;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static String reservationNo(long activityId, String userId) {
        return "rsv:" + activityId + ":" + userId;
    }

    // Redis 键统一用 hash tag {activityId}：同一活动相关键落在同一 slot，才能用 EVAL 原子操作（Cluster 要求）
    public static String stockKey(long activityId) { return "seckill:{" + activityId + "}:stock"; }
    public static String epochKey(long activityId) { return "seckill:{" + activityId + "}:epoch"; }
    public static String receiptKey(String reservationNo) {
        return "seckill:{" + activityTag(reservationNo) + "}:receipt:" + reservationNo;
    }
    public static String releaseReceiptKey(long activityId, String orderNo) {
        return "seckill:{" + activityId + "}:release:" + orderNo;
    }

    /** 从预扣号 rsv:&lt;activityId&gt;:&lt;userId&gt; 提取活动号作为 hash tag；无法解析时用自身。 */
    private static String activityTag(String reservationNo) {
        if (reservationNo != null && reservationNo.startsWith("rsv:")) {
            int i = reservationNo.indexOf(':', 4);
            if (i > 4) return reservationNo.substring(4, i);
        }
        return String.valueOf(reservationNo);
    }

    public static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(!fingerprint(1, "u1", 1).equals(fingerprint(1, "u1", 2)), "指纹应区分数量");
        check(!fingerprint(1, "u1", 1).equals(fingerprint(2, "u1", 1)), "指纹应区分活动");
        check(reservationNo(5, "u1").equals("rsv:5:u1"), "预扣号应稳定");
        Activity a = new Activity(1, 10, 0);
        check(a.dbInvariant() && a.available == 10, "初始库存不变量");
        a.available -= 3; a.locked += 3;
        check(a.dbInvariant(), "锁定后仍守恒");
        check(!a.rebuilding && a.active, "新活动初始为 ACTIVE 非重建");
        a.rebuilding = true;
        check(a.rebuilding, "可置为重建中");
        System.out.println("PASS seckill.SeckillModels: fingerprint, reservationNo, db invariant, rebuild flag");
    }
}
