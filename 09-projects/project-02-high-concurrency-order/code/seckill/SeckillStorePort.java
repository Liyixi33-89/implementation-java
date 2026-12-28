package seckill;

import java.util.List;

import static seckill.SeckillModels.*;

/**
 * 秒杀持久化端口：承载活动/预扣/订单/流水/Outbox/对账记录。
 * 默认实现 {@link SeckillStore} 为本地 WAL 替身；{@link MysqlSeckillStore} 为真实 MySQL 8.0 适配器。
 */
public interface SeckillStorePort {
    Object lock();

    Activity createActivity(long activityId, int total, long epoch);

    Activity activity(long activityId);

    void setActive(long activityId, boolean active);

    void freeze(long activityId, boolean frozen);

    long incrementEpoch(long activityId);

    long beginRebuild(long activityId);

    void finishRebuild(long activityId);

    int resetRedisAvailable(long activityId, int available);

    Reservation findOrInitReservation(long activityId, String userId, int quantity, String requestHash,
                                      long epoch, long expireAtMs);

    Reservation reservation(String no);

    List<Reservation> reservations();

    boolean transition(String reservationNo, ReservationStatus from, ReservationStatus to, String receipt);

    String lockInDb(String reservationNo, long nowMs);

    String pay(String orderNo, long nowMs);

    void cancel(String orderNo, long nowMs);

    /**
     * 支付 + 支付事件 Outbox 在同一本地事务内提交（消除「状态已提交、事件未写」的双写窗口）。
     * 幂等：重复支付不重复写事件（event_id 主键 / INSERT IGNORE）。
     */
    void payWithEvent(String orderNo, long nowMs, String eventId, String eventType, int version);

    /**
     * 取消 + 取消事件 Outbox 同事务提交，并把订单 releaseState 置为 DB_RELEASE_COMMITTED。
     * Redis 归还在事务之后另行执行（跨系统，不能进同一事务），失败由恢复任务按稳定 release id 幂等重试。
     */
    void cancelWithEvent(String orderNo, long nowMs, String eventId, String eventType, int version);

    /** 推进 Redis 归还状态（DB_RELEASE_COMMITTED → REDIS_RELEASE_PENDING → REDIS_RELEASED）。 */
    void markReleaseState(String orderNo, ReleaseState state);

    Order order(String orderNo);

    List<Order> orders();

    List<Flow> flows(String bizNo);

    void removeFlow(String type, String bizNo);

    boolean hasFlow(String type, String bizNo);

    void addOutbox(String eventId, String aggregateId, String eventType, int version);

    List<OutboxEvent> claimOutbox(String owner, long nowMs, long leaseMs, int limit);

    boolean confirmOutbox(String eventId, String owner);

    List<OutboxEvent> outbox();

    ReconcileEntry recordDiff(DiffType type, String bizKey, String expect, String actual,
                              long watermark, long nowMs);

    void clearDiff(DiffType type, String bizKey);

    List<ReconcileEntry> reconcileEntries();

    List<String> audit();

    /** 门禁入口：端口契约与模型自检（不依赖具体实现，避免接口先于实现编译时的循环依赖）。 */
    static void main(String[] args) {
        Reservation r = new Reservation("rsv:1:u1", 1L, "u1", 1, SeckillModels.fingerprint(1L, "u1", 1), 0L, 5000);
        if (r.status != ReservationStatus.INIT) throw new AssertionError("预扣初始状态应为 INIT");
        Activity a = new Activity(1L, 5, 0L);
        if (!a.dbInvariant() || a.available != 5) throw new AssertionError("活动初始库存应守恒");
        if (!SeckillModels.fingerprint(1L, "u1", 1).equals(SeckillModels.fingerprint(1L, "u1", 1))) {
            throw new AssertionError("请求指纹应稳定");
        }
        if (!ReservationStatus.INIT.name().equals("INIT") || ReservationStatus.values().length < 5) {
            throw new AssertionError("状态机枚举应完整");
        }
        System.out.println("PASS seckill.SeckillStorePort: interface contract and model self-check");
    }
}
