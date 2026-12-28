package seckill;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static seckill.SeckillModels.*;

/**
 * 秒杀持久化端口的 MySQL 8.0 InnoDB 实现（替换 SeckillStore 的 WAL 替身）。
 *
 * 语义与 SeckillStore 对齐，但把"单进程事务锁 + WAL"换成数据库事务与条件更新：
 * - 状态迁移用条件 UPDATE（WHERE status=?）保证并发只有一个赢家；
 * - DB 锁定/支付/取消在单个 JDBC 事务内原子更新活动库存、订单、流水；
 * - 流水唯一键 (flow_type, biz_no) 防重复；Outbox 主键防重复事件；
 * - 事务方法对 MySQL 1213/1205 做有限重试（20/40/80ms 退避）。
 *
 * 连接参数（不含硬编码口令）：KB_DB_URL / KB_DB_USER / KB_DB_PASSWORD 或 -Dkb.db.*；
 * 默认库 sk（与项目一 order_kb 隔离），未提供口令时不可用。
 */
public final class MysqlSeckillStore implements SeckillStorePort, AutoCloseable {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/sk?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";
    private static final int MAX_RETRIES = 3;

    private final Connection conn;
    private final String schemaSql;
    private int seq;

    public MysqlSeckillStore() throws SQLException {
        this(dbUrl(), dbUser(), dbPassword(), true);
    }

    public MysqlSeckillStore(String url, String user, String password) throws SQLException {
        this(url, user, password, true);
    }

    /** skipReset=false 时清空业务表（测试/演示用）；跨进程场景必须 skipReset=true。 */
    public MysqlSeckillStore(String url, String user, String password, boolean skipReset) throws SQLException {
        this.conn = java.sql.DriverManager.getConnection(url, user, password);
        this.conn.setAutoCommit(false);
        this.schemaSql = readSchema();
        ensureSchema();
        if (!skipReset) resetData();
    }

    private static String dbUrl() {
        return System.getProperty("kb.db.url", System.getenv().getOrDefault("KB_DB_URL", DEFAULT_URL));
    }

    private static String dbUser() {
        return System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root"));
    }

    private static String dbPassword() {
        return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", ""));
    }

    /** 目标库默认 sk；若用户通过 KB_DB_URL 指到别的库，用那个库。 */
    public static String defaultUrlForSk() { return DEFAULT_URL; }

    private static String readSchema() {
        try {
            Path p = Path.of("09-projects/project-02-high-concurrency-order/code/seckill/seckill_schema.sql");
            if (Files.exists(p)) return Files.readString(p);
        } catch (Exception ignored) { }
        throw new IllegalStateException("找不到 seckill_schema.sql");
    }

    private void ensureSchema() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'sk_activity'")) {
            rs.next();
            if (rs.getInt(1) > 0) {
                // 兼容旧库：补齐后加的序列表与 release_state 列
                try (Statement st2 = conn.createStatement()) {
                    st2.execute("CREATE TABLE IF NOT EXISTS sk_seq (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                    try (ResultSet c = st2.executeQuery(
                            "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() " +
                                    "AND table_name='sk_orders' AND column_name='release_state'")) {
                        c.next();
                        if (c.getInt(1) == 0) {
                            st2.execute("ALTER TABLE sk_orders ADD COLUMN release_state VARCHAR(24) NOT NULL DEFAULT 'NONE'");
                        }
                    }
                }
                conn.commit();
                return;
            }
        }
        try (Statement st = conn.createStatement()) {
            for (String stmt : schemaSql.split(";")) {
                String sql = stmt.trim();
                if (sql.isEmpty() || sql.startsWith("--")) continue;
                st.execute(sql.replaceFirst("(?is)^\\s*--[^\\n]*\\n", ""));
            }
        }
        conn.commit();
    }

    public void resetData() throws SQLException {
        try (Statement st = conn.createStatement()) {
            for (String t : List.of("sk_reconcile", "sk_audit", "sk_outbox", "sk_flow",
                    "sk_orders", "sk_reservation", "sk_activity", "sk_seq")) {
                st.execute("DELETE FROM " + t);
            }
            st.execute("ALTER TABLE sk_seq AUTO_INCREMENT = 1");
        }
        conn.commit();
    }

    @Override public Object lock() { return this; }

    @Override
    public void close() throws SQLException { conn.close(); }

    // ---- 活动与库存 ----

    @Override
    public Activity createActivity(long activityId, int total, long epoch) {
        return tx("createActivity", () -> {
            Activity existing = loadActivity(activityId);
            if (existing != null) { conn.commit(); return existing; }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sk_activity(activity_id, total, available, locked, sold, epoch, frozen, rebuilding, active) VALUES (?,?,?,0,0,?,0,0,1)")) {
                ps.setLong(1, activityId);
                ps.setInt(2, total);
                ps.setInt(3, total);
                ps.setLong(4, epoch);
                ps.executeUpdate();
            }
            conn.commit();
            return new Activity(activityId, total, epoch);
        });
    }

    @Override
    public Activity activity(long activityId) {
        synchronized (lock()) {
            return loadActivity(activityId);
        }
    }

    private Activity loadActivity(long activityId) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT activity_id, total, available, locked, sold, epoch, frozen, rebuilding, active FROM sk_activity WHERE activity_id=?")) {
            ps.setLong(1, activityId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Activity a = new Activity(rs.getLong(1), rs.getInt(2), rs.getLong(6));
                a.available = rs.getInt(3);
                a.locked = rs.getInt(4);
                a.sold = rs.getInt(5);
                a.frozen = rs.getBoolean(7);
                a.rebuilding = rs.getBoolean(8);
                a.active = rs.getBoolean(9);
                return a;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取活动失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void setActive(long activityId, boolean active) {
        tx("setActive", () -> {
            Activity a = requireActivity(activityId);
            if (a.frozen) throw new IllegalStateException("活动处于冻结/重建中，不能切换状态");
            try (PreparedStatement ps = conn.prepareStatement("UPDATE sk_activity SET active=? WHERE activity_id=?")) {
                ps.setBoolean(1, active);
                ps.setLong(2, activityId);
                ps.executeUpdate();
            }
            conn.commit();
            return null;
        });
    }

    @Override
    public void freeze(long activityId, boolean frozen) {
        tx("freeze", () -> {
            try (PreparedStatement ps = conn.prepareStatement("UPDATE sk_activity SET frozen=? WHERE activity_id=?")) {
                ps.setBoolean(1, frozen);
                ps.setLong(2, activityId);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("活动不存在: " + activityId);
            }
            conn.commit();
            return null;
        });
    }

    @Override
    public long incrementEpoch(long activityId) {
        return tx("incrementEpoch", () -> {
            requireActivity(activityId);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET epoch=epoch+1 WHERE activity_id=?")) {
                ps.setLong(1, activityId);
                ps.executeUpdate();
            }
            long next = loadActivity(activityId).epoch;
            conn.commit();
            return next;
        });
    }

    @Override
    public long beginRebuild(long activityId) {
        return tx("beginRebuild", () -> {
            requireActivity(activityId);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET rebuilding=1, epoch=epoch+1 WHERE activity_id=?")) {
                ps.setLong(1, activityId);
                ps.executeUpdate();
            }
            long next = loadActivity(activityId).epoch;
            conn.commit();
            return next;
        });
    }

    @Override
    public void finishRebuild(long activityId) {
        tx("finishRebuild", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET rebuilding=0, active=1 WHERE activity_id=?")) {
                ps.setLong(1, activityId);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("活动不存在: " + activityId);
            }
            conn.commit();
            return null;
        });
    }

    @Override
    public int resetRedisAvailable(long activityId, int available) {
        return tx("resetRedisAvailable", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET available=? WHERE activity_id=?")) {
                ps.setInt(1, available);
                ps.setLong(2, activityId);
                ps.executeUpdate();
            }
            conn.commit();
            return available;
        });
    }

    // ---- 预扣记录 ----

    @Override
    public Reservation findOrInitReservation(long activityId, String userId, int quantity, String requestHash,
                                             long epoch, long expireAtMs) {
        // 并发安全：INSERT IGNORE 作为原子抢占（唯一键 activity_id+user_id），
        // 跨进程同时为同一用户初始化时只有一个插入成功，其余回读既有记录并按指纹判定冲突/复用。
        return tx("findOrInitReservation", () -> {
            String no = reservationNo(activityId, userId);
            int inserted;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT IGNORE INTO sk_reservation(reservation_no, activity_id, user_id, quantity, request_hash, status, epoch, expire_at_ms) " +
                    "VALUES (?,?,?,?,?,'INIT',?,?)")) {
                ps.setString(1, no);
                ps.setLong(2, activityId);
                ps.setString(3, userId);
                ps.setInt(4, quantity);
                ps.setString(5, requestHash);
                ps.setLong(6, epoch);
                ps.setLong(7, expireAtMs);
                inserted = ps.executeUpdate();
            }
            if (inserted == 1) {
                conn.commit();
                return new Reservation(no, activityId, userId, quantity, requestHash, epoch, expireAtMs);
            }
            conn.commit(); // 结束 INSERT IGNORE 读视图，回读既有记录
            Reservation existing = findReservationByUser(activityId, userId);
            if (existing == null) return null; // 极端竞态：刚被删除
            if (!existing.requestHash.equals(requestHash)) return null; // 同键异参 → 冲突
            return existing;
        });
    }

    private Reservation lockReservation(String no) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT reservation_no, activity_id, user_id, quantity, request_hash, status, epoch, order_no, receipt, expire_at_ms " +
                "FROM sk_reservation WHERE reservation_no=? FOR UPDATE")) {
            ps.setString(1, no);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReservation(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("锁定预扣失败: " + e.getMessage(), e);
        }
    }

    private Reservation findReservationByUser(long activityId, String userId) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT reservation_no, activity_id, user_id, quantity, request_hash, status, epoch, order_no, receipt, expire_at_ms " +
                "FROM sk_reservation WHERE activity_id=? AND user_id=?")) {
            ps.setLong(1, activityId);
            ps.setString(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReservation(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取预扣失败: " + e.getMessage(), e);
        }
    }

    @Override
    public Reservation reservation(String no) {
        synchronized (lock()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT reservation_no, activity_id, user_id, quantity, request_hash, status, epoch, order_no, receipt, expire_at_ms " +
                    "FROM sk_reservation WHERE reservation_no=?")) {
                ps.setString(1, no);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? mapReservation(rs) : null;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("读取预扣失败: " + e.getMessage(), e);
            }
        }
    }

    private static Reservation mapReservation(ResultSet rs) throws SQLException {
        Reservation r = new Reservation(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getInt(4),
                rs.getString(5), rs.getLong(7), rs.getLong(10));
        r.status = ReservationStatus.valueOf(rs.getString(6));
        r.orderNo = rs.getString(8);
        r.receipt = rs.getString(9);
        return r;
    }

    @Override
    public List<Reservation> reservations() {
        synchronized (lock()) {
            List<Reservation> list = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT reservation_no, activity_id, user_id, quantity, request_hash, status, epoch, order_no, receipt, expire_at_ms " +
                         "FROM sk_reservation ORDER BY reservation_no")) {
                while (rs.next()) list.add(mapReservation(rs));
            } catch (SQLException e) {
                throw new IllegalStateException("读取预扣列表失败: " + e.getMessage(), e);
            }
            return list;
        }
    }

    @Override
    public boolean transition(String reservationNo, ReservationStatus from, ReservationStatus to, String receipt) {
        return tx("transition", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_reservation SET status=?, receipt=COALESCE(?, receipt) WHERE reservation_no=? AND status=?")) {
                ps.setString(1, to.name());
                ps.setString(2, receipt);
                ps.setString(3, reservationNo);
                ps.setString(4, from.name());
                int affected = ps.executeUpdate();
                conn.commit();
                return affected == 1;
            }
        });
    }

    // ---- DB 锁定 / 支付 / 取消 ----

    @Override
    public String lockInDb(String reservationNo, long nowMs) {
        return tx("lockInDb", () -> {
            // 跨进程幂等：sk_flow 唯一键 (flow_type, biz_no) 做原子占位。
            // INSERT IGNORE 成功的那一方独自扣库存建单；失败方（并发/重复）回读已建订单直接幂等返回。
            // 这样即使 FOR UPDATE 行锁在 REPEATABLE READ 快照下失效，也不会重复扣库存或撞唯一键。
            Reservation r = lockReservation(reservationNo);
            if (r == null) throw new IllegalStateException("预扣不存在: " + reservationNo);

            int lockFlowInserted;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT IGNORE INTO sk_flow(flow_type, biz_no, activity_id, quantity, delta_available, delta_locked, delta_sold, at_ms) " +
                    "VALUES ('LOCK', ?, ?, ?, ?, ?, 0, ?)")) {
                ps.setString(1, reservationNo);
                ps.setLong(2, r.activityId);
                ps.setInt(3, r.quantity);
                ps.setInt(4, -r.quantity);
                ps.setInt(5, r.quantity);
                ps.setLong(6, nowMs);
                lockFlowInserted = ps.executeUpdate();
            }
            if (lockFlowInserted == 0) {
                // 已被（并发/之前的）锁占用：回读已有订单幂等返回
                conn.commit();
                String existing = r.orderNo;
                if (existing == null) {
                    Order o = findOrderByReservation(reservationNo);
                    if (o == null) throw new IllegalStateException("流水存在但订单号缺失: " + reservationNo);
                    existing = o.orderNo;
                }
                return existing;
            }
            Activity a = requireActivity(r.activityId);
            if (a.available < r.quantity) throw new IllegalStateException("DB 可用不足: " + a.activityId);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET available=available-?, locked=locked+? WHERE activity_id=? AND available>=?")) {
                ps.setInt(1, r.quantity);
                ps.setInt(2, r.quantity);
                ps.setLong(3, r.activityId);
                ps.setInt(4, r.quantity);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("DB 可用不足: " + a.activityId);
            }
            long n = nextSeq();
            String orderNo = "ORD-" + n;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sk_orders(order_no, reservation_no, activity_id, user_id, quantity, expire_at_ms, status, version) " +
                    "VALUES (?,?,?,?,?,?,'WAIT_PAY',1)")) {
                ps.setString(1, orderNo);
                ps.setString(2, reservationNo);
                ps.setLong(3, r.activityId);
                ps.setString(4, r.userId);
                ps.setInt(5, r.quantity);
                ps.setLong(6, r.expireAtMs == 0 ? nowMs + 60_000 : r.expireAtMs);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_reservation SET status='CONFIRMED', order_no=? WHERE reservation_no=? AND status IN ('RESERVED','INIT')")) {
                ps.setString(1, orderNo);
                ps.setString(2, reservationNo);
                ps.executeUpdate();
            }
            conn.commit();
            return orderNo;
        });
    }

    private Order findOrderByReservation(String reservationNo) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT order_no, reservation_no, activity_id, user_id, quantity, expire_at_ms, status, version, release_state FROM sk_orders WHERE reservation_no=?")) {
            ps.setString(1, reservationNo);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapOrder(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取订单失败: " + e.getMessage(), e);
        }
    }

    /**
     * 支付 + 支付事件 Outbox 同事务提交：状态、库存、流水、Outbox 全部在同一本地事务内，
     * 进程在任意点崩溃都不会出现「订单已 PAID 但事件缺失」。
     */
    @Override
    public void payWithEvent(String orderNo, long nowMs, String eventId, String eventType, int version) {
        tx("payWithEvent", () -> {
            Order o = order(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            if (o.status == OrderStatus.PAID) {
                addOutboxLocked(eventId, orderNo, eventType, version); // 幂等补写（INSERT IGNORE）
                conn.commit();
                return null;
            }
            if (o.status != OrderStatus.WAIT_PAY) throw new IllegalStateException("订单状态不可支付: " + o.status);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_orders SET status='PAID', version=version+1 WHERE order_no=? AND status='WAIT_PAY' AND version=?")) {
                ps.setString(1, orderNo);
                ps.setInt(2, o.version);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("订单状态不可支付: " + o.status);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET locked=locked-?, sold=sold+? WHERE activity_id=? AND locked>=?")) {
                ps.setInt(1, o.quantity);
                ps.setInt(2, o.quantity);
                ps.setLong(3, o.activityId);
                ps.setInt(4, o.quantity);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("DB locked 不足");
            }
            addFlow("CONFIRM", o.reservationNo, o.activityId, o.quantity, 0, -o.quantity, o.quantity, nowMs);
            addOutboxLocked(eventId, orderNo, eventType, version);
            conn.commit();
            return null;
        });
    }

    /**
     * 取消 + 取消事件 Outbox 同事务提交，并把 release_state 置为 DB_RELEASE_COMMITTED。
     * Redis 归还发生在事务之后（跨系统），失败时状态停在 DB_RELEASE_COMMITTED，
     * 由 recover()/reconcile() 按稳定 release id 幂等重试。
     */
    @Override
    public void cancelWithEvent(String orderNo, long nowMs, String eventId, String eventType, int version) {
        tx("cancelWithEvent", () -> {
            Order o = order(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            if (o.status != OrderStatus.CANCELLED) {
                if (o.status != OrderStatus.WAIT_PAY) throw new IllegalStateException("订单状态不可取消: " + o.status);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE sk_orders SET status='CANCELLED', version=version+1, release_state='DB_RELEASE_COMMITTED' " +
                                "WHERE order_no=? AND status='WAIT_PAY' AND version=?")) {
                    ps.setString(1, orderNo);
                    ps.setInt(2, o.version);
                    if (ps.executeUpdate() != 1) throw new IllegalStateException("订单状态不可取消: " + o.status);
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE sk_activity SET locked=locked-?, available=available+? WHERE activity_id=? AND locked>=?")) {
                    ps.setInt(1, o.quantity);
                    ps.setInt(2, o.quantity);
                    ps.setLong(3, o.activityId);
                    ps.setInt(4, o.quantity);
                    if (ps.executeUpdate() != 1) throw new IllegalStateException("DB locked 不足");
                }
                addFlow("RELEASE", o.reservationNo, o.activityId, o.quantity, o.quantity, -o.quantity, 0, nowMs);
            }
            addOutboxLocked(eventId, orderNo, eventType, version);
            conn.commit();
            return null;
        });
    }

    @Override
    public void markReleaseState(String orderNo, ReleaseState state) {
        tx("markReleaseState", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_orders SET release_state=? WHERE order_no=?")) {
                ps.setString(1, state.name());
                ps.setString(2, orderNo);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("订单不存在: " + orderNo);
            }
            conn.commit();
            return null;
        });
    }

    /** 事务内写 Outbox（INSERT IGNORE 幂等）；调用方负责 commit。 */
    private void addOutboxLocked(String eventId, String aggregateId, String eventType, int version) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT IGNORE INTO sk_outbox(event_id, aggregate_id, event_type, aggregate_version, status, owner, lease_until_ms, retry_count) VALUES (?,?,?,?,'PENDING',NULL,0,0)")) {
            ps.setString(1, eventId);
            ps.setString(2, aggregateId);
            ps.setString(3, eventType);
            ps.setInt(4, version);
            ps.executeUpdate();
        }
    }

    @Override
    public String pay(String orderNo, long nowMs) {
        return tx("pay", () -> {
            Order o = order(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            if (o.status == OrderStatus.PAID) { conn.commit(); return orderNo; }
            if (o.status != OrderStatus.WAIT_PAY) throw new IllegalStateException("订单状态不可支付: " + o.status);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_orders SET status='PAID', version=version+1 WHERE order_no=? AND status='WAIT_PAY' AND version=?")) {
                ps.setString(1, orderNo);
                ps.setInt(2, o.version);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("订单状态不可支付: " + o.status);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET locked=locked-?, sold=sold+? WHERE activity_id=? AND locked>=?")) {
                ps.setInt(1, o.quantity);
                ps.setInt(2, o.quantity);
                ps.setLong(3, o.activityId);
                ps.setInt(4, o.quantity);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("DB locked 不足");
            }
            addFlow("CONFIRM", o.reservationNo, o.activityId, o.quantity, 0, -o.quantity, o.quantity, nowMs);
            conn.commit();
            return orderNo;
        });
    }

    @Override
    public void cancel(String orderNo, long nowMs) {
        tx("cancel", () -> {
            Order o = order(orderNo);
            if (o == null) throw new IllegalStateException("订单不存在: " + orderNo);
            if (o.status == OrderStatus.CANCELLED) { conn.commit(); return null; }
            if (o.status != OrderStatus.WAIT_PAY) throw new IllegalStateException("订单状态不可取消: " + o.status);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_orders SET status='CANCELLED', version=version+1, release_state='DB_RELEASE_COMMITTED' " +
                            "WHERE order_no=? AND status='WAIT_PAY' AND version=?")) {
                ps.setString(1, orderNo);
                ps.setInt(2, o.version);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("订单状态不可取消: " + o.status);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_activity SET locked=locked-?, available=available+? WHERE activity_id=? AND locked>=?")) {
                ps.setInt(1, o.quantity);
                ps.setInt(2, o.quantity);
                ps.setLong(3, o.activityId);
                ps.setInt(4, o.quantity);
                if (ps.executeUpdate() != 1) throw new IllegalStateException("DB locked 不足");
            }
            addFlow("RELEASE", o.reservationNo, o.activityId, o.quantity, o.quantity, -o.quantity, 0, nowMs);
            conn.commit();
            return null;
        });
    }

    @Override
    public Order order(String orderNo) {
        synchronized (lock()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT order_no, reservation_no, activity_id, user_id, quantity, expire_at_ms, status, version, release_state FROM sk_orders WHERE order_no=?")) {
                ps.setString(1, orderNo);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? mapOrder(rs) : null;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("读取订单失败: " + e.getMessage(), e);
            }
        }
    }

    @Override
    public List<Order> orders() {
        synchronized (lock()) {
            List<Order> list = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT order_no, reservation_no, activity_id, user_id, quantity, expire_at_ms, status, version, release_state FROM sk_orders ORDER BY order_no")) {
                while (rs.next()) list.add(mapOrder(rs));
            } catch (SQLException e) {
                throw new IllegalStateException("读取订单列表失败: " + e.getMessage(), e);
            }
            return list;
        }
    }

    private static Order mapOrder(ResultSet rs) throws SQLException {
        Order o = new Order(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4),
                rs.getInt(5), rs.getLong(6));
        o.status = OrderStatus.valueOf(rs.getString(7));
        o.version = rs.getInt(8);
        String state = rs.getString(9);
        o.releaseState = state == null ? ReleaseState.NONE : ReleaseState.valueOf(state);
        return o;
    }

    // ---- 流水 ----

    @Override
    public List<Flow> flows(String bizNo) {
        synchronized (lock()) {
            List<Flow> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT flow_type, biz_no, activity_id, quantity, delta_available, delta_locked, delta_sold, at_ms FROM sk_flow WHERE biz_no=? ORDER BY flow_id")) {
                ps.setString(1, bizNo);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapFlow(rs));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("读取流水失败: " + e.getMessage(), e);
            }
            return list;
        }
    }

    private static Flow mapFlow(ResultSet rs) throws SQLException {
        return new Flow(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getInt(4),
                rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getLong(8));
    }

    @Override
    public void removeFlow(String type, String bizNo) {
        tx("removeFlow", () -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM sk_flow WHERE flow_type=? AND biz_no=?")) {
                ps.setString(1, type);
                ps.setString(2, bizNo);
                ps.executeUpdate();
            }
            conn.commit();
            return null;
        });
    }

    @Override
    public boolean hasFlow(String type, String bizNo) {
        synchronized (lock()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT 1 FROM sk_flow WHERE flow_type=? AND biz_no=?")) {
                ps.setString(1, type);
                ps.setString(2, bizNo);
                try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
            } catch (SQLException e) {
                throw new IllegalStateException("读取流水失败: " + e.getMessage(), e);
            }
        }
    }

    private void addFlow(String type, String bizNo, long activityId, int qty,
                         int dAvailable, int dLocked, int dSold, long atMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT IGNORE INTO sk_flow(flow_type, biz_no, activity_id, quantity, delta_available, delta_locked, delta_sold, at_ms) VALUES (?,?,?,?,?,?,?,?)")) {
            ps.setString(1, type);
            ps.setString(2, bizNo);
            ps.setLong(3, activityId);
            ps.setInt(4, qty);
            ps.setInt(5, dAvailable);
            ps.setInt(6, dLocked);
            ps.setInt(7, dSold);
            ps.setLong(8, atMs);
            ps.executeUpdate();
        }
    }

    // ---- Outbox ----

    @Override
    public void addOutbox(String eventId, String aggregateId, String eventType, int version) {
        tx("addOutbox", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT IGNORE INTO sk_outbox(event_id, aggregate_id, event_type, aggregate_version, status, owner, lease_until_ms, retry_count) VALUES (?,?,?,?,'PENDING',NULL,0,0)")) {
                ps.setString(1, eventId);
                ps.setString(2, aggregateId);
                ps.setString(3, eventType);
                ps.setInt(4, version);
                ps.executeUpdate();
            }
            conn.commit();
            return null;
        });
    }

    @Override
    public List<OutboxEvent> claimOutbox(String owner, long nowMs, long leaseMs, int limit) {
        return tx("claimOutbox", () -> {
            List<OutboxEvent> claimed = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT event_id, aggregate_id, event_type, aggregate_version, status, owner, lease_until_ms, retry_count " +
                    "FROM sk_outbox WHERE status='PENDING' OR (status='CLAIMED' AND lease_until_ms < ?) " +
                    "ORDER BY event_id LIMIT ? FOR UPDATE SKIP LOCKED")) {
                ps.setLong(1, nowMs);
                ps.setInt(2, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String eventId = rs.getString(1);
                        try (PreparedStatement upd = conn.prepareStatement(
                                "UPDATE sk_outbox SET status='CLAIMED', owner=?, lease_until_ms=? " +
                                "WHERE event_id=? AND (status='PENDING' OR (status='CLAIMED' AND lease_until_ms < ?))")) {
                            upd.setString(1, owner);
                            upd.setLong(2, nowMs + leaseMs);
                            upd.setString(3, eventId);
                            upd.setLong(4, nowMs);
                            if (upd.executeUpdate() == 1) {
                                claimed.add(new OutboxEvent(eventId, rs.getString(2), rs.getString(3), rs.getInt(4),
                                        OutboxStatus.CLAIMED, owner, nowMs + leaseMs, rs.getInt(8)));
                            }
                        }
                    }
                }
            }
            conn.commit();
            return claimed;
        });
    }

    @Override
    public boolean confirmOutbox(String eventId, String owner) {
        return tx("confirmOutbox", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sk_outbox SET status='PUBLISHED' WHERE event_id=? AND owner=? AND status='CLAIMED'")) {
                ps.setString(1, eventId);
                ps.setString(2, owner);
                boolean ok = ps.executeUpdate() == 1;
                conn.commit();
                return ok;
            }
        });
    }

    @Override
    public List<OutboxEvent> outbox() {
        synchronized (lock()) {
            List<OutboxEvent> list = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT event_id, aggregate_id, event_type, aggregate_version, status, owner, lease_until_ms, retry_count FROM sk_outbox ORDER BY event_id")) {
                while (rs.next()) {
                    list.add(new OutboxEvent(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                            OutboxStatus.valueOf(rs.getString(5)), rs.getString(6), rs.getLong(7), rs.getInt(8)));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("读取 Outbox 失败: " + e.getMessage(), e);
            }
            return list;
        }
    }

    // ---- 对账记录 ----

    @Override
    public ReconcileEntry recordDiff(DiffType type, String bizKey, String expect, String actual,
                                     long watermark, long nowMs) {
        return tx("recordDiff", () -> {
            try (PreparedStatement sel = conn.prepareStatement(
                    "SELECT rounds, status, first_seen_at_ms FROM sk_reconcile WHERE diff_type=? AND biz_key=? FOR UPDATE")) {
                sel.setString(1, type.name());
                sel.setString(2, bizKey);
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        int rounds = rs.getInt(1) + 1;
                        int status = rs.getInt(2);
                        long firstSeen = rs.getLong(3);
                        try (PreparedStatement upd = conn.prepareStatement(
                                "UPDATE sk_reconcile SET rounds=?, expect_value=?, actual_value=?, watermark=? WHERE diff_type=? AND biz_key=?")) {
                            upd.setInt(1, rounds);
                            upd.setString(2, expect);
                            upd.setString(3, actual);
                            upd.setLong(4, watermark);
                            upd.setString(5, type.name());
                            upd.setString(6, bizKey);
                            upd.executeUpdate();
                        }
                        conn.commit();
                        return new ReconcileEntry(type.name(), bizKey, rounds, status, expect, actual, watermark, firstSeen);
                    }
                    try (PreparedStatement ins = conn.prepareStatement(
                            "INSERT INTO sk_reconcile(diff_type, biz_key, rounds, status, expect_value, actual_value, watermark, first_seen_at_ms) VALUES (?,?,1,0,?,?,?,?)")) {
                        ins.setString(1, type.name());
                        ins.setString(2, bizKey);
                        ins.setString(3, expect);
                        ins.setString(4, actual);
                        ins.setLong(5, watermark);
                        ins.setLong(6, nowMs);
                        ins.executeUpdate();
                    }
                    conn.commit();
                    return new ReconcileEntry(type.name(), bizKey, 1, 0, expect, actual, watermark, nowMs);
                }
            }
        });
    }

    @Override
    public void clearDiff(DiffType type, String bizKey) {
        tx("clearDiff", () -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM sk_reconcile WHERE diff_type=? AND biz_key=?")) {
                ps.setString(1, type.name());
                ps.setString(2, bizKey);
                ps.executeUpdate();
            }
            conn.commit();
            return null;
        });
    }

    @Override
    public List<ReconcileEntry> reconcileEntries() {
        synchronized (lock()) {
            List<ReconcileEntry> list = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT diff_type, biz_key, rounds, status, expect_value, actual_value, watermark, first_seen_at_ms FROM sk_reconcile")) {
                while (rs.next()) {
                    list.add(new ReconcileEntry(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4),
                            rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8)));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("读取对账记录失败: " + e.getMessage(), e);
            }
            return list;
        }
    }

    @Override
    public List<String> audit() {
        synchronized (lock()) {
            List<String> list = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT message FROM sk_audit ORDER BY audit_id")) {
                while (rs.next()) list.add(rs.getString(1));
            } catch (SQLException ignored) {
                // sk_audit 仅用于演示，可空
            }
            return list;
        }
    }

    // ---- 内部工具 ----

    private Activity requireActivity(long activityId) {
        Activity a = loadActivity(activityId);
        if (a == null) throw new IllegalStateException("活动不存在: " + activityId);
        return a;
    }

    private long nextSeq() throws SQLException {
        // 多进程/多连接并发安全：自增序列表 + 本连接 LAST_INSERT_ID（不再用 SELECT MAX）
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO sk_seq() VALUES ()", Statement.RETURN_GENERATED_KEYS)) {
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) {
                    long v = Math.max(rs.getLong(1), 1);
                    seq = (int) Math.max(seq, v);
                    return v;
                }
            }
        }
        return ++seq;
    }

    /** 门禁入口：MySQL 可达时跑最小 CRUD 自检，不可达时 SKIP + 离线 schema 校验。 */
    public static void main(String[] args) {
        boolean reachable = false;
        try (Connection c = java.sql.DriverManager.getConnection(dbUrl(), dbUser(), dbPassword())) {
            reachable = c.isValid(2);
        } catch (Exception ignored) {
        }
        if (reachable) {
            try (MysqlSeckillStore s = new MysqlSeckillStore(dbUrl(), dbUser(), dbPassword(), false)) {
                s.createActivity(900L, 3, 0L);
                Reservation r = s.findOrInitReservation(900L, "u1", 1, SeckillModels.fingerprint(900L, "u1", 1), 0L, 5000);
                if (r == null || r.status != ReservationStatus.INIT) throw new AssertionError("应初始化 INIT");
                String order = s.lockInDb(r.reservationNo, 6000);
                if (s.activity(900L).locked != 1 || s.activity(900L).available != 2) throw new AssertionError("锁定库存不符");
                if (!order.equals(s.lockInDb(r.reservationNo, 6000))) throw new AssertionError("重复锁定应幂等");
                s.pay(order, 7000);
                if (s.activity(900L).sold != 1) throw new AssertionError("支付后 sold 应为 1");
                System.out.println("PASS seckill.MysqlSeckillStore: init, lock idempotent, pay on real MySQL");
            } catch (SQLException e) {
                throw new IllegalStateException("MysqlSeckillStore 自检失败", e);
            }
            return;
        }
        String ddl;
        try {
            ddl = readSchema();
        } catch (RuntimeException e) {
            ddl = "";
        }
        if (!ddl.contains("CREATE TABLE sk_activity") || !ddl.contains("CREATE TABLE sk_outbox")) {
            throw new AssertionError("离线 schema 检查失败");
        }
        System.out.println("SKIP seckill.MysqlSeckillStore: MySQL 不可达");
        System.out.println("PASS seckill.MysqlSeckillStore: offline schema check only");
    }

    @FunctionalInterface
    private interface Tx<T> {
        T run() throws SQLException;
    }

    /**
     * 单个 JDBC Connection 不能并发使用：事务方法必须串行化（同一把锁，可重入）。
     * 多进程实例各自持有自己的连接，互不共享该锁；跨进程并发靠数据库唯一键/条件更新/行锁保证。
     */
    private <T> T tx(String op, Tx<T> work) {
        synchronized (lock()) {
            return txLocked(op, work);
        }
    }

    private <T> T txLocked(String op, Tx<T> work) {
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return work.run();
            } catch (SQLException e) {
                try { conn.rollback(); } catch (SQLException ignored) {}
                int code = e.getErrorCode();
                if ((code == 1213 || code == 1205) && attempt <= MAX_RETRIES) {
                    try { Thread.sleep(20L * (1L << (attempt - 1))); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    continue;
                }
                throw new IllegalStateException(op + " 失败: " + e.getMessage(), e);
            }
        }
    }
}
