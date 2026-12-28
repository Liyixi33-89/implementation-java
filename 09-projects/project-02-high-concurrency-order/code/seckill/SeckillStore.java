package seckill;

import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static seckill.SeckillModels.*;

/**
 * 本地数据库替身（单进程事务锁 + Append-Only WAL）：
 * 承载活动/预扣记录/订单/库存流水/Outbox/对账记录，模拟 §3.5 表结构与唯一键。
 * Redis 只是可重建视图；恢复以本存储中的意图与状态为准。
 */
public final class SeckillStore implements SeckillStorePort {
    private final Path walFile;
    private final Object lock = new Object();
    private final Map<Long, Activity> activities = new LinkedHashMap<>();
    private final Map<String, Reservation> reservations = new LinkedHashMap<>();
    private final Map<String, String> reservationByUser = new LinkedHashMap<>(); // activityId|userId -> reservationNo
    private final Map<String, Order> orders = new LinkedHashMap<>();
    private final List<Flow> flows = new ArrayList<>();
    private final Map<String, Flow> flowUnique = new LinkedHashMap<>();           // type|bizNo
    private final List<OutboxEvent> outbox = new ArrayList<>();
    private final Map<String, ReconcileEntry> reconcile = new LinkedHashMap<>();   // diffType|bizKey
    private final List<String> audit = new ArrayList<>();
    private long seq;

    public SeckillStore(Path walFile) {
        this.walFile = walFile;
        if (walFile != null && Files.exists(walFile)) replay();
    }

    public Object lock() { return lock; }

    // ---- 活动与库存 ----

    public Activity createActivity(long activityId, int total, long epoch) {
        synchronized (lock) {
            Activity a = activities.get(activityId);
            if (a != null) return a;
            Activity created = new Activity(activityId, total, epoch);
            activities.put(activityId, created);
            appendWal("ACTIVITY", String.valueOf(activityId), String.valueOf(total), String.valueOf(epoch));
            return created;
        }
    }

    public Activity activity(long activityId) {
        synchronized (lock) { return activities.get(activityId); }
    }

    public void setActive(long activityId, boolean active) {
        synchronized (lock) {
            Activity a = requireActivity(activityId);
            if (a.frozen) throw new IllegalStateException("活动处于冻结/重建中，不能切换状态");
            a.active = active;
            appendWal("ACTIVE", String.valueOf(activityId), String.valueOf(active));
        }
    }

    public void freeze(long activityId, boolean frozen) {
        synchronized (lock) {
            Activity a = requireActivity(activityId);
            a.frozen = frozen;
            appendWal("FREEZE", String.valueOf(activityId), String.valueOf(frozen));
        }
    }

    /** 新 epoch：旧 worker 命令在新 epoch 下被拒绝。 */
    public long incrementEpoch(long activityId) {
        synchronized (lock) {
            Activity a = requireActivity(activityId);
            a.epoch++;
            appendWal("EPOCH", String.valueOf(activityId), String.valueOf(a.epoch));
            return a.epoch;
        }
    }

    /** 重建开始：置 REBUILDING（拒绝写入）并递增 epoch（旧 epoch 命令全部失效）。 */
    public long beginRebuild(long activityId) {
        synchronized (lock) {
            Activity a = requireActivity(activityId);
            a.rebuilding = true;
            a.epoch++;
            appendWal("REBUILD", String.valueOf(activityId), "BEGIN", String.valueOf(a.epoch));
            return a.epoch;
        }
    }

    /** 重建结束（新 epoch 生效）：恢复 ACTIVE。 */
    public void finishRebuild(long activityId) {
        synchronized (lock) {
            Activity a = requireActivity(activityId);
            a.rebuilding = false;
            a.active = true;
            appendWal("REBUILD", String.valueOf(activityId), "FINISH", String.valueOf(a.epoch));
        }
    }

    public int resetRedisAvailable(long activityId, int available) {
        synchronized (lock) {
            Activity a = requireActivity(activityId);
            // 重建视图：available 由调用方（Redis 同步）给；locked/sold 来自 DB 事实
            a.available = available;
            appendWal("REDIS_AVAILABLE", String.valueOf(activityId), String.valueOf(available));
            return available;
        }
    }

    // ---- 预扣记录 ----

    /** 短事务 A：按 (activityId, userId) 查已有预扣；不存在则插入 INIT。同键不同指纹 → null（冲突）。 */
    public Reservation findOrInitReservation(long activityId, String userId, int quantity, String requestHash,
                                             long epoch, long expireAtMs) {
        synchronized (lock) {
            String key = activityId + "|" + userId;
            String existingNo = reservationByUser.get(key);
            if (existingNo != null) {
                Reservation existing = reservations.get(existingNo);
                if (!existing.requestHash.equals(requestHash)) return null; // 同键不同参 → 冲突
                return existing;
            }
            String no = reservationNo(activityId, userId);
            Reservation created = new Reservation(no, activityId, userId, quantity, requestHash, epoch, expireAtMs);
            reservations.put(no, created);
            reservationByUser.put(key, no);
            appendWal("RESV", no, String.valueOf(activityId), userId, String.valueOf(quantity),
                    requestHash, String.valueOf(epoch), String.valueOf(expireAtMs));
            return created;
        }
    }

    public Reservation reservation(String no) {
        synchronized (lock) { return reservations.get(no); }
    }

    public List<Reservation> reservations() {
        synchronized (lock) { return new ArrayList<>(reservations.values()); }
    }

    public boolean transition(String reservationNo, ReservationStatus from, ReservationStatus to, String receipt) {
        synchronized (lock) {
            Reservation r = reservations.get(reservationNo);
            if (r == null || r.status != from) return false;
            r.status = to;
            if (receipt != null) r.receipt = receipt;
            appendWal("RESV_STATUS", reservationNo, to.name(), receipt == null ? "" : receipt);
            return true;
        }
    }

    // ---- DB 锁定（②）与确认/释放（③④） ----

    /** ② DB 确认锁定：available -= qty, locked += qty；唯一键 (LOCK, orderNo) 防重复锁。 */
    public String lockInDb(String reservationNo, long nowMs) {
        synchronized (lock) {
            Reservation r = reservations.get(reservationNo);
            if (r == null) throw new IllegalStateException("预扣不存在: " + reservationNo);
            Activity a = requireActivity(r.activityId);
            String bizNo = reservationNo;
            if (flowUnique.containsKey("LOCK|" + bizNo)) {
                if (r.orderNo == null) throw new IllegalStateException("流水存在但订单号缺失: " + reservationNo);
                return r.orderNo;     // 重复锁定：幂等返回已建订单号
            }
            String orderNo = "ORD:" + reservationNo;
            if (a.available < r.quantity) throw new IllegalStateException("DB 可用不足: " + a.activityId);
            String order = orders.containsKey(orderNo) ? orderNo : "ORD-" + (++seq);
            a.available -= r.quantity;
            a.locked += r.quantity;
            if (!a.dbInvariant()) throw new IllegalStateException("库存守恒被破坏");
            addFlow("LOCK", bizNo, r.activityId, r.quantity, -r.quantity, r.quantity, 0, nowMs);
            Order created = new Order(order, reservationNo, r.activityId, r.userId, r.quantity,
                    r.expireAtMs == 0 ? nowMs + 60_000 : r.expireAtMs);
            orders.put(order, created);
            r.orderNo = order;
            if (r.status == ReservationStatus.RESERVED || r.status == ReservationStatus.INIT) {
                r.status = ReservationStatus.CONFIRMED;
            }
            appendWal("LOCK", reservationNo, order, String.valueOf(nowMs));
            return order;
        }
    }

    public String pay(String orderNo, long nowMs) {
        synchronized (lock) {
            Order o = orders.get(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            if (o.status == OrderStatus.PAID) return orderNo;       // 幂等
            if (o.status != OrderStatus.WAIT_PAY) throw new IllegalStateException("订单状态不可支付: " + o.status);
            Activity a = requireActivity(o.activityId);
            if (a.locked < o.quantity) throw new IllegalStateException("DB locked 不足");
            a.locked -= o.quantity;
            a.sold += o.quantity;
            if (!a.dbInvariant()) throw new IllegalStateException("库存守恒被破坏");
            addFlow("CONFIRM", o.reservationNo, o.activityId, o.quantity, 0, -o.quantity, o.quantity, nowMs);
            o.status = OrderStatus.PAID;
            o.version++;
            appendWal("PAY", orderNo, String.valueOf(nowMs));
            return orderNo;
        }
    }

    public void cancel(String orderNo, long nowMs) {
        synchronized (lock) {
            Order o = orders.get(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            if (o.status == OrderStatus.CANCELLED) return;
            if (o.status != OrderStatus.WAIT_PAY) throw new IllegalStateException("订单状态不可取消: " + o.status);
            Activity a = requireActivity(o.activityId);
            if (a.locked < o.quantity) throw new IllegalStateException("DB locked 不足");
            a.locked -= o.quantity;
            a.available += o.quantity;
            if (!a.dbInvariant()) throw new IllegalStateException("库存守恒被破坏");
            addFlow("RELEASE", o.reservationNo, o.activityId, o.quantity, o.quantity, -o.quantity, 0, nowMs);
            o.status = OrderStatus.CANCELLED;
            o.version++;
            o.releaseState = ReleaseState.DB_RELEASE_COMMITTED;
            appendWal("CANCEL", orderNo, String.valueOf(nowMs));
        }
    }

    @Override
    public void payWithEvent(String orderNo, long nowMs, String eventId, String eventType, int version) {
        synchronized (lock) { // 同一把锁 = 同一本地事务：状态与事件要么都写，要么都不写
            pay(orderNo, nowMs);
            addOutboxLocked(eventId, orderNo, eventType, version);
        }
    }

    @Override
    public void cancelWithEvent(String orderNo, long nowMs, String eventId, String eventType, int version) {
        synchronized (lock) {
            cancel(orderNo, nowMs);
            addOutboxLocked(eventId, orderNo, eventType, version);
        }
    }

    @Override
    public void markReleaseState(String orderNo, ReleaseState state) {
        synchronized (lock) {
            Order o = orders.get(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            o.releaseState = state;
            appendWal("REL_STATE", orderNo, state.name());
        }
    }

    public Order order(String orderNo) {
        synchronized (lock) { return orders.get(orderNo); }
    }

    public List<Order> orders() {
        synchronized (lock) { return new ArrayList<>(orders.values()); }
    }

    public List<Flow> flows(String bizNo) {
        synchronized (lock) {
            List<Flow> result = new ArrayList<>();
            for (Flow f : flows) if (f.bizNo().equals(bizNo)) result.add(f);
            return result;
        }
    }

    /** 仅用于测试：删除某条流水，模拟流水未写入。 */
    public void removeFlow(String type, String bizNo) {
        synchronized (lock) {
            String key = type + "|" + bizNo;
            Flow removed = flowUnique.remove(key);
            if (removed != null) flows.remove(removed);
        }
    }

    public boolean hasFlow(String type, String bizNo) {
        synchronized (lock) { return flowUnique.containsKey(type + "|" + bizNo); }
    }

    private void addFlow(String type, String bizNo, long activityId, int qty,
                         int dAvailable, int dLocked, int dSold, long atMs) {
        String key = type + "|" + bizNo;
        if (flowUnique.containsKey(key)) return;
        Flow f = new Flow(type, bizNo, activityId, qty, dAvailable, dLocked, dSold, atMs);
        flows.add(f);
        flowUnique.put(key, f);
    }

    // ---- Outbox ----

    public void addOutbox(String eventId, String aggregateId, String eventType, int version) {
        synchronized (lock) {
            addOutboxLocked(eventId, aggregateId, eventType, version);
        }
    }

    /** 调用方必须已持有 lock（与业务状态变更同事务）。 */
    private void addOutboxLocked(String eventId, String aggregateId, String eventType, int version) {
        for (OutboxEvent e : outbox) if (e.eventId().equals(eventId)) return;
        outbox.add(new OutboxEvent(eventId, aggregateId, eventType, version, OutboxStatus.PENDING, null, 0, 0));
        appendWal("OUTBOX", eventId, aggregateId, eventType, String.valueOf(version));
    }

    public List<OutboxEvent> claimOutbox(String owner, long nowMs, long leaseMs, int limit) {
        synchronized (lock) {
            List<OutboxEvent> claimed = new ArrayList<>();
            for (int i = 0; i < outbox.size() && claimed.size() < limit; i++) {
                OutboxEvent e = outbox.get(i);
                boolean claimable = e.status() == OutboxStatus.PENDING
                        || (e.status() == OutboxStatus.CLAIMED && e.leaseUntilMs() < nowMs);
                if (!claimable) continue;
                OutboxEvent updated = new OutboxEvent(e.eventId(), e.aggregateId(), e.eventType(),
                        e.aggregateVersion(), OutboxStatus.CLAIMED, owner, nowMs + leaseMs, e.retryCount());
                outbox.set(i, updated);
                claimed.add(updated);
                appendWal("OB_CLAIM", e.eventId(), owner, String.valueOf(nowMs + leaseMs));
            }
            return claimed;
        }
    }

    public boolean confirmOutbox(String eventId, String owner) {
        synchronized (lock) {
            for (int i = 0; i < outbox.size(); i++) {
                OutboxEvent e = outbox.get(i);
                if (!e.eventId().equals(eventId)) continue;
                if (e.status() != OutboxStatus.CLAIMED || !owner.equals(e.owner())) return false;
                outbox.set(i, new OutboxEvent(e.eventId(), e.aggregateId(), e.eventType(),
                        e.aggregateVersion(), OutboxStatus.PUBLISHED, owner, e.leaseUntilMs(), e.retryCount()));
                appendWal("OB_CONFIRM", eventId, owner);
                return true;
            }
            return false;
        }
    }

    public List<OutboxEvent> outbox() {
        synchronized (lock) { return new ArrayList<>(outbox); }
    }

    // ---- 对账记录（uk (diffType, bizKey)） ----

    public ReconcileEntry recordDiff(DiffType type, String bizKey, String expect, String actual,
                                     long watermark, long nowMs) {
        synchronized (lock) {
            String key = type + "|" + bizKey;
            ReconcileEntry existing = reconcile.get(key);
            if (existing != null) {
                ReconcileEntry updated = new ReconcileEntry(type.name(), bizKey, existing.rounds() + 1,
                        existing.status(), expect, actual, watermark, existing.firstSeenAtMs());
                reconcile.put(key, updated);
                appendWal("RECON", type.name(), bizKey, String.valueOf(updated.rounds()));
                return updated;
            }
            ReconcileEntry created = new ReconcileEntry(type.name(), bizKey, 1, 0, expect, actual, watermark, nowMs);
            reconcile.put(key, created);
            appendWal("RECON", type.name(), bizKey, "1");
            return created;
        }
    }

    public void clearDiff(DiffType type, String bizKey) {
        synchronized (lock) {
            if (reconcile.remove(type + "|" + bizKey) != null) {
                appendWal("RECON_CLEAR", type.name(), bizKey);
            }
        }
    }

    public List<ReconcileEntry> reconcileEntries() {
        synchronized (lock) { return new ArrayList<>(reconcile.values()); }
    }

    private Activity requireActivity(long activityId) {
        Activity a = activities.get(activityId);
        if (a == null) throw new IllegalStateException("活动不存在: " + activityId);
        return a;
    }

    public List<String> audit() {
        synchronized (lock) { return new ArrayList<>(audit); }
    }

    // ---- WAL ----

    private void appendWal(String op, String... fields) {
        if (walFile == null) return;
        StringBuilder sb = new StringBuilder(op);
        for (String f : fields) sb.append('\t').append(f == null ? "" : f.replace('\t', ' ').replace('\n', ' '));
        try {
            if (walFile.getParent() != null) Files.createDirectories(walFile.getParent());
            try (FileChannel ch = FileChannel.open(walFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ch.write(java.nio.ByteBuffer.wrap((sb + "\n").getBytes(StandardCharsets.UTF_8)));
                ch.force(false);
            }
        } catch (Exception e) {
            throw new IllegalStateException("WAL 追加失败", e);
        }
    }

    private void replay() {
        try {
            for (String line : Files.readAllLines(walFile, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                String[] p = line.split("\t", -1);
                switch (p[0]) {
                    case "ACTIVITY" -> {
                        Activity a = new Activity(Long.parseLong(p[1]), Integer.parseInt(p[2]), Long.parseLong(p[3]));
                        activities.put(a.activityId, a);
                    }
                    case "ACTIVE" -> activities.get(Long.parseLong(p[1])).active = Boolean.parseBoolean(p[2]);
                    case "FREEZE" -> activities.get(Long.parseLong(p[1])).frozen = Boolean.parseBoolean(p[2]);
                    case "EPOCH" -> {
                        Activity a = activities.get(Long.parseLong(p[1]));
                        long e = Long.parseLong(p[2]); a.epoch = e; seq = Math.max(seq, e);
                    }
                    case "REBUILD" -> {
                        Activity a = activities.get(Long.parseLong(p[1]));
                        a.epoch = Long.parseLong(p[3]);
                        a.rebuilding = "BEGIN".equals(p[2]);
                        if (!a.rebuilding) a.active = true;
                    }
                    case "REDIS_AVAILABLE" -> activities.get(Long.parseLong(p[1])).available = Integer.parseInt(p[2]);
                    case "RESV" -> {
                        Reservation r = new Reservation(p[1], Long.parseLong(p[2]), p[3], Integer.parseInt(p[4]), p[5],
                                Long.parseLong(p[6]), Long.parseLong(p[7]));
                        reservations.put(r.reservationNo, r);
                        reservationByUser.put(r.activityId + "|" + r.userId, r.reservationNo);
                    }
                    case "RESV_STATUS" -> {
                        Reservation r = reservations.get(p[1]);
                        r.status = ReservationStatus.valueOf(p[2]);
                        if (!p[3].isEmpty()) r.receipt = p[3];
                    }
                    case "LOCK" -> {
                        Reservation r = reservations.get(p[1]);
                        String orderNo = p[2];
                        Activity a = activities.get(r.activityId);
                        if (!flowUnique.containsKey("LOCK|" + r.reservationNo)) {
                            a.available -= r.quantity; a.locked += r.quantity;
                            addFlow("LOCK", r.reservationNo, r.activityId, r.quantity, -r.quantity, r.quantity, 0, Long.parseLong(p[3]));
                        }
                        orders.putIfAbsent(orderNo, new Order(orderNo, r.reservationNo, r.activityId, r.userId, r.quantity,
                                r.expireAtMs == 0 ? Long.parseLong(p[3]) + 60_000 : r.expireAtMs));
                        r.orderNo = orderNo;
                        r.status = ReservationStatus.CONFIRMED;
                    }
                    case "PAY" -> {
                        Order o = orders.get(p[1]);
                        Activity a = activities.get(o.activityId);
                        if (o.status == OrderStatus.WAIT_PAY) {
                            a.locked -= o.quantity; a.sold += o.quantity;
                            addFlow("CONFIRM", o.reservationNo, o.activityId, o.quantity, 0, -o.quantity, o.quantity, Long.parseLong(p[2]));
                            o.status = OrderStatus.PAID; o.version++;
                        }
                    }
                    case "CANCEL" -> {
                        Order o = orders.get(p[1]);
                        Activity a = activities.get(o.activityId);
                        if (o.status == OrderStatus.WAIT_PAY) {
                            a.locked -= o.quantity; a.available += o.quantity;
                            addFlow("RELEASE", o.reservationNo, o.activityId, o.quantity, o.quantity, -o.quantity, 0, Long.parseLong(p[2]));
                            o.status = OrderStatus.CANCELLED; o.version++;
                            o.releaseState = ReleaseState.DB_RELEASE_COMMITTED;
                        }
                    }
                    case "REL_STATE" -> {
                        Order o = orders.get(p[1]);
                        if (o != null) o.releaseState = ReleaseState.valueOf(p[2]);
                    }
                    case "OUTBOX" -> outbox.add(new OutboxEvent(p[1], p[2], p[3], Integer.parseInt(p[4]),
                            OutboxStatus.PENDING, null, 0, 0));
                    case "OB_CLAIM" -> updateOutbox(p[1], OutboxStatus.CLAIMED, p[2], Long.parseLong(p[3]), null);
                    case "OB_CONFIRM" -> updateOutbox(p[1], OutboxStatus.PUBLISHED, p[2], null, null);
                    case "RECON" -> {
                        String key = p[1] + "|" + p[2];
                        ReconcileEntry e = reconcile.get(key);
                        if (e == null) reconcile.put(key, new ReconcileEntry(p[1], p[2], Integer.parseInt(p[3]), 0, "", "", 0, 0));
                        else reconcile.put(key, new ReconcileEntry(p[1], p[2], Integer.parseInt(p[3]), e.status(), e.expect(), e.actual(), e.watermark(), e.firstSeenAtMs()));
                    }
                    case "RECON_CLEAR" -> reconcile.remove(p[1] + "|" + p[2]);
                    default -> { /* 忽略未知 WAL 操作，保持前向兼容 */ }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("WAL 重放失败", e);
        }
    }

    private void updateOutbox(String eventId, OutboxStatus status, String owner, Long leaseUntil, Integer retries) {
        for (int i = 0; i < outbox.size(); i++) {
            OutboxEvent e = outbox.get(i);
            if (!e.eventId().equals(eventId)) continue;
            outbox.set(i, new OutboxEvent(e.eventId(), e.aggregateId(), e.eventType(), e.aggregateVersion(),
                    status, owner, leaseUntil == null ? e.leaseUntilMs() : leaseUntil,
                    retries == null ? e.retryCount() : retries));
            return;
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("seckill-store-");
        try {
            Path wal = dir.resolve("store.wal");
            SeckillStore store = new SeckillStore(wal);
            store.createActivity(10L, 5, 0);
            Reservation r = store.findOrInitReservation(10L, "u1", 2, fingerprint(10L, "u1", 2), 0, 1000);
            check(r != null && r.status == ReservationStatus.INIT, "初始预扣应为 INIT");
            Reservation same = store.findOrInitReservation(10L, "u1", 2, fingerprint(10L, "u1", 2), 0, 1000);
            check(same == r, "同键同参应复用同一条记录");
            check(store.findOrInitReservation(10L, "u1", 3, fingerprint(10L, "u1", 3), 0, 1000) == null,
                    "同键异参应冲突（null）");
            String orderNo = store.lockInDb(r.reservationNo, 2000);
            check(store.activity(10L).available == 3 && store.activity(10L).locked == 2, "DB 锁定后库存守恒");
            check(orderNo.equals(store.lockInDb(r.reservationNo, 2000)), "重复锁定应幂等返回同一订单");
            store.pay(orderNo, 3000);
            check(store.activity(10L).sold == 2 && store.activity(10L).locked == 0, "支付后 sold 应为 2");

            SeckillStore reopened = new SeckillStore(wal);
            check(reopened.activity(10L).available == 3 && reopened.activity(10L).sold == 2, "重放后应一致");
            check(reopened.orders.get(orderNo).status == OrderStatus.PAID, "重放后订单应为 PAID");
            System.out.println("PASS seckill.SeckillStore: init, conflict, lock idempotent, pay, WAL replay");
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
    }
}
