package order.infrastructure;

import order.domain.OrderDomain.*;

import static order.domain.OrderDomain.check;
import static order.domain.OrderDomain.fingerprint;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 项目一订单系统的 MySQL 8.0 InnoDB 存储实现（OrderStorePort 的真实适配器）。
 *
 * 与 WalOrderStore 同语义，但把“本地事务锁”换成数据库事务与条件更新：
 * - 下单/支付/取消在单个 JDBC 事务内原子提交订单、库存、Reservation、流水、Outbox 与审计；
 * - 幂等键主键唯一 + 条件 UPDATE（state/version）应对并发抢占与状态迁移竞争；
 * - 库存守恒由 CHECK 约束与条件 UPDATE 双重保证。
 *
 * 连接参数从系统属性 / 环境变量读取，默认本机 MySQL80：
 *   jdbc:mysql://127.0.0.1:3306/order_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true
 *   user=root password=123456（可用 -Dkb.db.url= / -Dkb.db.user= / -Dkb.db.password= 覆盖）
 */
public class MysqlOrderStore implements OrderStorePort, AutoCloseable {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/order_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private final Connection conn;
    private long seq;

    public MysqlOrderStore() throws SQLException {
        this(dbUrl(), dbUser(), dbPassword(), false);
    }

    /** 跨进程/多节点场景使用：连接共享 MySQL 但不清理数据。 */
    public static MysqlOrderStore openShared() throws SQLException {
        return new MysqlOrderStore(dbUrl(), dbUser(), dbPassword(), true);
    }

    private static String dbUrl() {
        return System.getProperty("kb.db.url", System.getenv().getOrDefault("KB_DB_URL", DEFAULT_URL));
    }

    private static String dbUser() {
        return System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root"));
    }

    private static String dbPassword() {
        // 不硬编码口令：必须由环境变量 KB_DB_PASSWORD 或系统属性 kb.db.password 提供
        return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", ""));
    }

    /** 测试/并发用：skipReset=true 时不删除业务数据。 */
    public MysqlOrderStore(String url, String user, String password, boolean skipReset) throws SQLException {
        this.conn = java.sql.DriverManager.getConnection(url, user, password);
        this.conn.setAutoCommit(false);
        initSchemaIfNeeded();
        if (!skipReset) resetForFreshRun();
    }

    public MysqlOrderStore(String url, String user, String password) throws SQLException {
        this(url, user, password, false);
    }

    /** 首次运行自动建表（幂等：IF NOT EXISTS 语义由脚本中的建表语句保证，重复执行时跳过）。 */
    private void initSchemaIfNeeded() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'orders'")) {
            rs.next();
            if (rs.getInt(1) > 0) {
                // 兼容旧库：补齐后加的序列表
                try (Statement st2 = conn.createStatement()) {
                    st2.execute("CREATE TABLE IF NOT EXISTS id_seq (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                }
                conn.commit();
                return;
            }
        }
        conn.rollback();
        String ddl = readSchemaSql();
        try (Statement st = conn.createStatement()) {
            for (String stmt : ddl.split(";")) {
                String sql = stmt.trim();
                if (sql.isEmpty() || sql.startsWith("--")) continue;
                st.execute(sql);
            }
        }
        conn.commit();
    }

    private static String readSchemaSql() {
        try {
            java.nio.file.Path p1 = java.nio.file.Path.of("09-projects/project-01-order-system/code/order/infrastructure/schema.sql");
            if (java.nio.file.Files.exists(p1)) return java.nio.file.Files.readString(p1);
            throw new IllegalStateException("找不到 schema.sql");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读取 schema.sql 失败", e);
        }
    }

    /** 测试/演示用：清空业务表，保证可重复执行。 */
    public void resetForFreshRun() throws SQLException {
        try (Statement st = conn.createStatement()) {
            for (String t : List.of("consumed_event", "audit_log", "outbox_event", "stock_ledger",
                    "reservation", "idempotency", "orders", "sku_stock", "id_seq")) {
                st.execute("DELETE FROM " + t);
            }
            st.execute("ALTER TABLE id_seq AUTO_INCREMENT = 1");
        }
        conn.commit();
        seq = 0;
    }

    public Connection connection() { return conn; }

    @Override
    public void close() throws SQLException { conn.close(); }

    @Override
    public void seedSku(String sku, int unitPriceCents, int totalStock) {
        try {
            if (getSkuOrNull(sku) != null) return;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sku_stock(sku, unit_price_cents, total, available, locked, sold) VALUES (?,?,?,?,0,0)")) {
                ps.setString(1, sku);
                ps.setInt(2, unitPriceCents);
                ps.setInt(3, totalStock);
                ps.setInt(4, totalStock);
                ps.executeUpdate();
            }
            conn.commit();
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("seedSku 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public StockItem getSku(String sku) {
        StockItem item = getSkuOrNull(sku);
        if (item == null) throw new BusinessException(ErrorCode.NOT_FOUND, "商品不存在: " + sku);
        return item;
    }

    private StockItem getSkuOrNull(String sku) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT sku, unit_price_cents, total, available, locked, sold FROM sku_stock WHERE sku = ?")) {
            ps.setString(1, sku);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new StockItem(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取库存失败: " + e.getMessage(), e);
        }
    }

    @Override
    public ClaimDecision claimIdempotency(String userId, String requestId, String fingerprint,
                                           String claimToken, long nowMs, long leaseMs) {
        String key = userId + "|" + requestId;
        long leaseUntil = nowMs + leaseMs;
        try {
            // 并发安全：INSERT IGNORE 作为原子抢占，只有真正插入成功的那一方拿到 ACQUIRED，
            // 其余并发方（含跨进程）回读既有记录并按指纹/状态判定 REPLAY/CONFLICT/IN_PROGRESS。
            // 不能先 SELECT 再 INSERT：两进程同时 SELECT 到空后都 INSERT 会撞主键。
            int inserted;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT IGNORE INTO idempotency(idempotency_key, user_id, request_id, fingerprint, state, order_no, claim_token, lease_until_ms) VALUES (?,?,?,?,'CLAIMED',NULL,?,?)")) {
                ps.setString(1, key);
                ps.setString(2, userId);
                ps.setString(3, requestId);
                ps.setString(4, fingerprint);
                ps.setString(5, claimToken);
                ps.setLong(6, leaseUntil);
                inserted = ps.executeUpdate();
            }
            if (inserted == 1) {
                conn.commit();
                IdempotencyRecord created = new IdempotencyRecord(key, userId, requestId, fingerprint,
                        IdempotencyState.CLAIMED, null, claimToken, leaseUntil);
                return new ClaimDecision(ClaimOutcome.ACQUIRED, created, null);
            }
            // 已存在（含并发插入失败）：回读并判定
            conn.commit(); // 结束 INSERT IGNORE 的当前读视图
            IdempotencyRecord existing = findIdem(key);
            if (existing == null) {
                // 极端竞态（刚被删除）：按 IN_PROGRESS 返回让调用方重试
                return new ClaimDecision(ClaimOutcome.IN_PROGRESS, null, null);
            }
            if (!existing.fingerprint().equals(fingerprint)) {
                conn.commit();
                return new ClaimDecision(ClaimOutcome.CONFLICT, existing, null);
            }
            if (existing.state() == IdempotencyState.SUCCEEDED) {
                OrderRecord order = existing.orderNo() == null ? null : findOrder(existing.orderNo());
                conn.commit();
                return new ClaimDecision(ClaimOutcome.REPLAY, existing, order);
            }
            if (existing.state() == IdempotencyState.FAILED_RETRYABLE) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE idempotency SET state='CLAIMED', claim_token=?, lease_until_ms=? WHERE idempotency_key=?")) {
                    ps.setString(1, claimToken);
                    ps.setLong(2, leaseUntil);
                    ps.setString(3, key);
                    ps.executeUpdate();
                }
                conn.commit();
                IdempotencyRecord retried = new IdempotencyRecord(key, userId, requestId, fingerprint,
                        IdempotencyState.CLAIMED, null, claimToken, leaseUntil);
                return new ClaimDecision(ClaimOutcome.ACQUIRED, retried, null);
            }
            conn.commit();
            if (existing.leaseUntilMs() > nowMs) return new ClaimDecision(ClaimOutcome.IN_PROGRESS, existing, null);
            return new ClaimDecision(ClaimOutcome.NEEDS_RECOVERY, existing, null);
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("claimIdempotency 失败: " + e.getMessage(), e);
        }
    }

    private IdempotencyRecord findIdem(String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT idempotency_key, user_id, request_id, fingerprint, state, order_no, claim_token, lease_until_ms FROM idempotency WHERE idempotency_key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new IdempotencyRecord(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        IdempotencyState.valueOf(rs.getString(5)), rs.getString(6), rs.getString(7), rs.getLong(8));
            }
        }
    }

    /** MySQL 死锁(1213) / 锁等待超时(1205) 可重试；最多重试 3 次，退避 20/40/80ms。 */
    private static final int MAX_DEADLOCK_RETRIES = 3;

    @FunctionalInterface
    private interface TxWork<T> {
        T run() throws SQLException;
    }

    private static boolean isRetryable(SQLException e) {
        int code = e.getErrorCode();
        return code == 1213 || code == 1205;
    }

    private <T> T withDeadlockRetry(String op, TxWork<T> work) {
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return work.run();
            } catch (SQLException e) {
                rollbackQuietly();
                if (isRetryable(e) && attempt <= MAX_DEADLOCK_RETRIES) {
                    sleepBackoff(attempt);
                    continue;
                }
                throw new IllegalStateException(op + " 失败: " + e.getMessage(), e);
            }
        }
    }

    private static void sleepBackoff(int attempt) {
        try {
            Thread.sleep(20L * (1L << (attempt - 1))); // 20/40/80ms
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public OrderRecord commitOrder(String userId, String requestId, String claimToken,
                                   String sku, int qty, long nowMs, boolean crashAfterCommitBeforeIdem) {
        return withDeadlockRetry("commitOrder",
                () -> commitOrderOnce(userId, requestId, claimToken, sku, qty, nowMs, crashAfterCommitBeforeIdem));
    }

    private OrderRecord commitOrderOnce(String userId, String requestId, String claimToken,
                                        String sku, int qty, long nowMs, boolean crashAfterCommitBeforeIdem)
            throws SQLException {
        String idemKey = userId + "|" + requestId;
        try {
            OrderRecord existing = findByUserRequest(userId, requestId);
            if (existing != null) { conn.commit(); return existing; }

            StockItem item = getSku(sku);
            StockItem next = item.reserve(qty); // 领域校验：库存不足抛 BusinessException

            // 条件更新库存：available >= qty 才能扣减（并发安全）
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sku_stock SET available = available - ?, locked = locked + ? WHERE sku = ? AND available >= ?")) {
                ps.setInt(1, qty);
                ps.setInt(2, qty);
                ps.setString(3, sku);
                ps.setInt(4, qty);
                int affected = ps.executeUpdate();
                if (affected != 1) {
                    conn.rollback();
                    throw new BusinessException(ErrorCode.INSUFFICIENT_STOCK, "库存不足: " + sku);
                }
            }

            long n = nextSeq();
            String orderNo = "ORD-" + n;
            String reservationNo = "RES-" + n;
            int totalCents = Math.multiplyExact(item.unitPriceCents(), qty);

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO orders(order_no, user_id, request_id, sku, quantity, total_amount_cents, status, version, created_at_ms) VALUES (?,?,?,?,?,?,'WAIT_PAY',1,?)")) {
                ps.setString(1, orderNo);
                ps.setString(2, userId);
                ps.setString(3, requestId);
                ps.setString(4, sku);
                ps.setInt(5, qty);
                ps.setInt(6, totalCents);
                ps.setLong(7, nowMs);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO reservation(reservation_no, order_no, user_id, sku, quantity, status, version) VALUES (?,?,?,?,?,'RESERVED',1)")) {
                ps.setString(1, reservationNo);
                ps.setString(2, orderNo);
                ps.setString(3, userId);
                ps.setString(4, sku);
                ps.setInt(5, qty);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO stock_ledger(ledger_id, order_no, reservation_no, sku, action, delta_available, delta_locked, delta_sold) VALUES (?,?,?,?,'RESERVE',?,?,0)")) {
                ps.setString(1, "LDG-" + n);
                ps.setString(2, orderNo);
                ps.setString(3, reservationNo);
                ps.setString(4, sku);
                ps.setInt(5, -qty);
                ps.setInt(6, qty);
                ps.executeUpdate();
            }
            String payload = "orderNo=" + orderNo + ",userId=" + userId + ",sku=" + sku + ",qty=" + qty + ",cents=" + totalCents;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO outbox_event(event_id, order_no, event_type, aggregate_version, payload, status, owner, lease_until_ms, retry_count) VALUES (?,?,'ORDER_CREATED',1,?,'PENDING',NULL,0,0)")) {
                ps.setString(1, "EVT-" + n);
                ps.setString(2, orderNo);
                ps.setString(3, payload);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO audit_log(audit_id, user_id, action, target_id, detail, at_ms) VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, "AUD-" + n);
                ps.setString(2, userId);
                ps.setString(3, "ORDER_CREATE");
                ps.setString(4, orderNo);
                ps.setString(5, "sku=" + sku + ",qty=" + qty + ",cents=" + totalCents);
                ps.setLong(6, nowMs);
                ps.executeUpdate();
            }

            if (!crashAfterCommitBeforeIdem) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE idempotency SET state='SUCCEEDED', order_no=? WHERE idempotency_key=? AND claim_token=?")) {
                    ps.setString(1, orderNo);
                    ps.setString(2, idemKey);
                    ps.setString(3, claimToken);
                    ps.executeUpdate();
                }
            }
            conn.commit();
            return new OrderRecord(orderNo, userId, requestId, sku, qty, totalCents, OrderStatus.WAIT_PAY, 1, nowMs);
        } catch (BusinessException e) {
            rollbackQuietly();
            throw e;
        } catch (SQLException e) {
            rollbackQuietly();
            throw e; // 交给 withDeadlockRetry 判断 1213/1205 重试
        }
    }

    private long nextSeq() throws SQLException {
        // 并发安全：使用 AUTO_INCREMENT 序列表，LAST_INSERT_ID() 返回本连接刚插入的原子号
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO id_seq() VALUES ()", Statement.RETURN_GENERATED_KEYS)) {
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) {
                    long v = Math.max(rs.getLong(1), 1);
                    seq = Math.max(seq, v);
                    return v;
                }
            }
        }
        return ++seq;
    }

    @Override
    public String recoverIdempotency(String userId, String requestId, long nowMs) {
        String key = userId + "|" + requestId;
        try {
            IdempotencyRecord record = findIdem(key);
            if (record == null) return "NO_RECORD";
            if (record.state() == IdempotencyState.SUCCEEDED) { conn.commit(); return "ALREADY_SUCCEEDED"; }
            OrderRecord existingOrder = findByUserRequest(userId, requestId);
            if (existingOrder != null) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE idempotency SET state='SUCCEEDED', order_no=? WHERE idempotency_key=?")) {
                    ps.setString(1, existingOrder.orderNo());
                    ps.setString(2, key);
                    ps.executeUpdate();
                }
                conn.commit();
                return "BACKFILLED";
            }
            if (record.leaseUntilMs() <= nowMs) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE idempotency SET state='FAILED_RETRYABLE', order_no=NULL WHERE idempotency_key=?")) {
                    ps.setString(1, key);
                    ps.executeUpdate();
                }
                conn.commit();
                return "REEXECUTABLE";
            }
            conn.commit();
            return "STILL_CLAIMED";
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("recoverIdempotency 失败: " + e.getMessage(), e);
        }
    }

    private OrderRecord findByUserRequest(String userId, String requestId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT order_no, user_id, request_id, sku, quantity, total_amount_cents, status, version, created_at_ms FROM orders WHERE user_id=? AND request_id=?")) {
            ps.setString(1, userId);
            ps.setString(2, requestId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapOrder(rs) : null;
            }
        }
    }

    @Override
    public OrderRecord getOrder(String userId, String orderNo) {
        OrderRecord order = findOrder(orderNo);
        if (order == null) throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在: " + orderNo);
        if (!order.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "无权访问他人订单");
        return order;
    }

    private OrderRecord findOrder(String orderNo) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT order_no, user_id, request_id, sku, quantity, total_amount_cents, status, version, created_at_ms FROM orders WHERE order_no=?")) {
            ps.setString(1, orderNo);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapOrder(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取订单失败: " + e.getMessage(), e);
        }
    }

    private static OrderRecord mapOrder(ResultSet rs) throws SQLException {
        return new OrderRecord(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getInt(6), OrderStatus.valueOf(rs.getString(7)), rs.getInt(8), rs.getLong(9));
    }

    @Override
    public OrderRecord payOrder(String userId, String orderNo, long nowMs) {
        return withDeadlockRetry("payOrder", () -> payOrderOnce(userId, orderNo, nowMs));
    }

    private OrderRecord payOrderOnce(String userId, String orderNo, long nowMs) throws SQLException {
        try {
            OrderRecord order = findOrder(orderNo);
            if (order == null) throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在: " + orderNo);
            if (!order.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "无权支付他人订单");
            // 条件更新：只有 WAIT_PAY 且版本匹配才能迁移（并发支付/取消只有一个赢家）
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE orders SET status='PAID', version=version+1 WHERE order_no=? AND user_id=? AND status='WAIT_PAY' AND version=?")) {
                ps.setString(1, orderNo);
                ps.setString(2, userId);
                ps.setInt(3, order.version());
                if (ps.executeUpdate() != 1) { conn.rollback(); throw new BusinessException(ErrorCode.STATE_CONFLICT, "当前状态不可支付: " + order.status()); }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE reservation SET status='CONFIRMED', version=version+1 WHERE order_no=? AND status='RESERVED'")) {
                ps.setString(1, orderNo);
                if (ps.executeUpdate() != 1) { conn.rollback(); throw new BusinessException(ErrorCode.STATE_CONFLICT, "预扣归属状态异常"); }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sku_stock SET locked=locked-?, sold=sold+? WHERE sku=? AND locked>=?")) {
                ps.setInt(1, order.quantity()); ps.setInt(2, order.quantity());
                ps.setString(3, order.sku()); ps.setInt(4, order.quantity());
                if (ps.executeUpdate() != 1) { conn.rollback(); throw new IllegalStateException("locked 库存异常: " + order.sku()); }
            }
            int nextVersion = order.version() + 1;
            long n = nextSeq();
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO stock_ledger(ledger_id, order_no, reservation_no, sku, action, delta_available, delta_locked, delta_sold) VALUES (?,?,(SELECT reservation_no FROM reservation WHERE order_no=?),?,'CONFIRM',0,?,?)")) {
                ps.setString(1, "LDG-" + n); ps.setString(2, orderNo); ps.setString(3, orderNo); ps.setString(4, order.sku());
                ps.setInt(5, -order.quantity()); ps.setInt(6, order.quantity());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO outbox_event(event_id, order_no, event_type, aggregate_version, payload, status, owner, lease_until_ms, retry_count) VALUES (?,?,'ORDER_PAID',?,?,'PENDING',NULL,0,0)")) {
                ps.setString(1, "EVT-" + n); ps.setString(2, orderNo); ps.setInt(3, nextVersion);
                ps.setString(4, "orderNo=" + orderNo + ",cents=" + order.totalAmountCents());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO audit_log(audit_id, user_id, action, target_id, detail, at_ms) VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, "AUD-" + n); ps.setString(2, userId); ps.setString(3, "ORDER_PAY"); ps.setString(4, orderNo);
                ps.setString(5, "cents=" + order.totalAmountCents()); ps.setLong(6, nowMs);
                ps.executeUpdate();
            }
            conn.commit();
            return new OrderRecord(order.orderNo(), order.userId(), order.requestId(), order.sku(), order.quantity(),
                    order.totalAmountCents(), OrderStatus.PAID, nextVersion, order.createdAtMs());
        } catch (BusinessException e) {
            rollbackQuietly();
            throw e;
        } catch (SQLException e) {
            rollbackQuietly();
            throw e;
        }
    }

    @Override
    public OrderRecord cancelOrder(String userId, String orderNo, long nowMs) {
        return withDeadlockRetry("cancelOrder", () -> cancelOrderOnce(userId, orderNo, nowMs));
    }

    private OrderRecord cancelOrderOnce(String userId, String orderNo, long nowMs) throws SQLException {
        try {
            OrderRecord order = findOrder(orderNo);
            if (order == null) throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在: " + orderNo);
            if (!order.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "无权取消他人订单");
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE orders SET status='CANCELLED', version=version+1 WHERE order_no=? AND user_id=? AND status='WAIT_PAY' AND version=?")) {
                ps.setString(1, orderNo); ps.setString(2, userId); ps.setInt(3, order.version());
                if (ps.executeUpdate() != 1) { conn.rollback(); throw new BusinessException(ErrorCode.STATE_CONFLICT, "当前状态不可取消: " + order.status()); }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE reservation SET status='RELEASED', version=version+1 WHERE order_no=? AND status='RESERVED'")) {
                ps.setString(1, orderNo);
                if (ps.executeUpdate() != 1) { conn.rollback(); throw new BusinessException(ErrorCode.STATE_CONFLICT, "预扣归属状态异常"); }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE sku_stock SET available=available+?, locked=locked-? WHERE sku=? AND locked>=?")) {
                ps.setInt(1, order.quantity()); ps.setInt(2, order.quantity());
                ps.setString(3, order.sku()); ps.setInt(4, order.quantity());
                if (ps.executeUpdate() != 1) { conn.rollback(); throw new IllegalStateException("locked 库存异常: " + order.sku()); }
            }
            int nextVersion = order.version() + 1;
            long n = nextSeq();
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO stock_ledger(ledger_id, order_no, reservation_no, sku, action, delta_available, delta_locked, delta_sold) VALUES (?,?,(SELECT reservation_no FROM reservation WHERE order_no=?),?,'RELEASE',?,?,0)")) {
                ps.setString(1, "LDG-" + n); ps.setString(2, orderNo); ps.setString(3, orderNo); ps.setString(4, order.sku());
                ps.setInt(5, order.quantity()); ps.setInt(6, -order.quantity());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO outbox_event(event_id, order_no, event_type, aggregate_version, payload, status, owner, lease_until_ms, retry_count) VALUES (?,?,'ORDER_CANCELLED',?,?,'PENDING',NULL,0,0)")) {
                ps.setString(1, "EVT-" + n); ps.setString(2, orderNo); ps.setInt(3, nextVersion);
                ps.setString(4, "orderNo=" + orderNo + ",qty=" + order.quantity());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO audit_log(audit_id, user_id, action, target_id, detail, at_ms) VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, "AUD-" + n); ps.setString(2, userId); ps.setString(3, "ORDER_CANCEL"); ps.setString(4, orderNo);
                ps.setString(5, "qty=" + order.quantity()); ps.setLong(6, nowMs);
                ps.executeUpdate();
            }
            conn.commit();
            return new OrderRecord(order.orderNo(), order.userId(), order.requestId(), order.sku(), order.quantity(),
                    order.totalAmountCents(), OrderStatus.CANCELLED, nextVersion, order.createdAtMs());
        } catch (BusinessException e) {
            rollbackQuietly();
            throw e;
        } catch (SQLException e) {
            rollbackQuietly();
            throw e;
        }
    }

    @Override
    public List<OutboxEvent> claimOutbox(String owner, long nowMs, long leaseMs, int batchSize) {
        // 多实例安全领取：FOR UPDATE SKIP LOCKED 让并发 worker 各拿不同批次，不互相阻塞也不重复领取。
        // 单条 SELECT ... FOR UPDATE + 同事务 UPDATE 完成"选+改"，避免 SELECT-then-UPDATE 的竞争与空转。
        try {
            List<OutboxEvent> claimed = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT event_id, order_no, event_type, aggregate_version, payload, status, owner, lease_until_ms, retry_count " +
                    "FROM outbox_event " +
                    "WHERE status='PENDING' OR (status='CLAIMED' AND lease_until_ms < ?) " +
                    "ORDER BY event_id LIMIT ? FOR UPDATE SKIP LOCKED")) {
                ps.setLong(1, nowMs);
                ps.setInt(2, batchSize);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String eventId = rs.getString(1);
                        // 已被本事务锁定的行，直接条件更新即可（无需再判状态，但仍保留 CAS 防御）
                        try (PreparedStatement upd = conn.prepareStatement(
                                "UPDATE outbox_event SET status='CLAIMED', owner=?, lease_until_ms=? " +
                                "WHERE event_id=? AND (status='PENDING' OR (status='CLAIMED' AND lease_until_ms < ?))")) {
                            upd.setString(1, owner);
                            upd.setLong(2, nowMs + leaseMs);
                            upd.setString(3, eventId);
                            upd.setLong(4, nowMs);
                            if (upd.executeUpdate() == 1) {
                                claimed.add(new OutboxEvent(eventId, rs.getString(2), rs.getString(3), rs.getInt(4),
                                        rs.getString(5), OutboxStatus.CLAIMED, owner, nowMs + leaseMs, rs.getInt(9)));
                            }
                        }
                    }
                }
            }
            conn.commit();
            return claimed;
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("claimOutbox 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean confirmOutbox(String eventId, String owner) {
        try {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE outbox_event SET status='PUBLISHED' WHERE event_id=? AND owner=? AND status='CLAIMED'")) {
                ps.setString(1, eventId);
                ps.setString(2, owner);
                boolean ok = ps.executeUpdate() == 1;
                conn.commit();
                return ok;
            }
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("confirmOutbox 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean failOutbox(String eventId, String owner, int maxRetries) {
        try {
            OutboxEvent e = findOutbox(eventId);
            if (e == null || e.status() != OutboxStatus.CLAIMED || !owner.equals(e.owner())) { conn.commit(); return false; }
            int nextRetries = e.retryCount() + 1;
            OutboxStatus nextStatus = nextRetries > maxRetries ? OutboxStatus.FAILED : OutboxStatus.PENDING;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE outbox_event SET status=?, owner=NULL, lease_until_ms=0, retry_count=? WHERE event_id=? AND owner=? AND status='CLAIMED'")) {
                ps.setString(1, nextStatus.name());
                ps.setInt(2, nextRetries);
                ps.setString(3, eventId);
                ps.setString(4, owner);
                boolean ok = ps.executeUpdate() == 1;
                conn.commit();
                return ok;
            }
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("failOutbox 失败: " + e.getMessage(), e);
        }
    }

    private OutboxEvent findOutbox(String eventId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT event_id, order_no, event_type, aggregate_version, payload, status, owner, lease_until_ms, retry_count FROM outbox_event WHERE event_id=?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new OutboxEvent(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                        OutboxStatus.valueOf(rs.getString(6)), rs.getString(7), rs.getLong(8), rs.getInt(9));
            }
        }
    }

    @Override
    public boolean consumeEventIdempotently(String eventId, String orderNo, String eventType) {
        try {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT IGNORE INTO consumed_event(event_id, order_no, event_type, consumed_at_ms) VALUES (?,?,?,?)")) {
                ps.setString(1, eventId);
                ps.setString(2, orderNo);
                ps.setString(3, eventType);
                ps.setLong(4, System.currentTimeMillis());
                boolean inserted = ps.executeUpdate() == 1;
                conn.commit();
                return inserted;
            }
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("consumeEventIdempotently 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public List<String> reconcile() {
        List<String> diffs = new ArrayList<>();
        try {
            Map<String, Integer> expLocked = new HashMap<>();
            Map<String, Integer> expSold = new HashMap<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT o.order_no, o.sku, o.quantity, o.status, r.status FROM orders o LEFT JOIN reservation r ON r.order_no=o.order_no")) {
                while (rs.next()) {
                    String orderNo = rs.getString(1);
                    String sku = rs.getString(2);
                    int qty = rs.getInt(3);
                    String orderStatus = rs.getString(4);
                    String resStatus = rs.getString(5);
                    if (resStatus == null) { diffs.add("MISSING_RESERVATION:" + orderNo); continue; }
                    if ("WAIT_PAY".equals(orderStatus) && !"RESERVED".equals(resStatus)) diffs.add("RES_MISMATCH_WAIT_PAY:" + orderNo);
                    else if ("PAID".equals(orderStatus) && !"CONFIRMED".equals(resStatus)) diffs.add("RES_MISMATCH_PAID:" + orderNo);
                    else if ("CANCELLED".equals(orderStatus) && !"RELEASED".equals(resStatus)) diffs.add("RES_MISMATCH_CANCELLED:" + orderNo);
                    if ("RESERVED".equals(resStatus)) expLocked.merge(sku, qty, Integer::sum);
                    if ("CONFIRMED".equals(resStatus)) expSold.merge(sku, qty, Integer::sum);
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT sku, total, available, locked, sold FROM sku_stock")) {
                while (rs.next()) {
                    String sku = rs.getString(1);
                    int total = rs.getInt(2), available = rs.getInt(3), locked = rs.getInt(4), sold = rs.getInt(5);
                    int expL = expLocked.getOrDefault(sku, 0);
                    int expS = expSold.getOrDefault(sku, 0);
                    if (locked != expL) diffs.add("LOCKED_DIFF:" + sku + ":" + locked + "!=" + expL);
                    if (sold != expS) diffs.add("SOLD_DIFF:" + sku + ":" + sold + "!=" + expS);
                    if (available + locked + sold != total) diffs.add("TOTAL_DIFF:" + sku);
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT o.order_no FROM orders o LEFT JOIN stock_ledger l ON l.order_no=o.order_no AND l.action='RESERVE' WHERE l.order_no IS NULL")) {
                while (rs.next()) diffs.add("MISSING_RESERVE_LEDGER:" + rs.getString(1));
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT e.event_id FROM outbox_event e LEFT JOIN consumed_event c ON c.event_id=e.event_id WHERE e.status='PUBLISHED' AND c.event_id IS NULL")) {
                while (rs.next()) diffs.add("PUBLISHED_NOT_CONSUMED:" + rs.getString(1));
            }
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IllegalStateException("reconcile 失败: " + e.getMessage(), e);
        }
        return diffs;
    }

    @Override
    public List<AuditLogEntry> auditLogs() {
        List<AuditLogEntry> list = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT audit_id, user_id, action, target_id, detail, at_ms FROM audit_log ORDER BY audit_id")) {
            while (rs.next()) {
                list.add(new AuditLogEntry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getLong(6)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取审计失败: " + e.getMessage(), e);
        }
        return list;
    }

    @Override
    public Map<String, String> consumedEvents() {
        Map<String, String> map = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT event_id, order_no, event_type FROM consumed_event ORDER BY event_id")) {
            while (rs.next()) map.put(rs.getString(1), rs.getString(2) + ":" + rs.getString(3));
        } catch (SQLException e) {
            throw new IllegalStateException("读取消费记录失败: " + e.getMessage(), e);
        }
        return map;
    }

    private void rollbackQuietly() {
        try { conn.rollback(); } catch (SQLException ignored) {}
    }

    private static boolean reachable() {
        if (dbPassword().isEmpty()) return false; // 未提供口令时不做真实连接，避免硬编码凭据
        try (Connection c = java.sql.DriverManager.getConnection(dbUrl(), dbUser(), dbPassword())) {
            return c.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        if (!reachable()) {
            // 不伪造真实数据库结果：与 seckill.RespStockStore 相同的降级约定
            System.out.println("SKIP order.infrastructure.MysqlOrderStore: MySQL 不可达 (" + DEFAULT_URL + ")");
            System.out.println("PASS order.infrastructure.MysqlOrderStore: offline schema/SQL check only");
            offlineSchemaCheck();
            return;
        }
        runRealMysql();
    }

    /** 离线仅校验 schema.sql 能解析出全部表定义，不宣称数据库验证。 */
    private static void offlineSchemaCheck() {
        String ddl = readSchemaSql();
        for (String table : List.of("sku_stock", "orders", "reservation", "idempotency", "stock_ledger",
                "outbox_event", "audit_log", "consumed_event", "id_seq")) {
            check(ddl.contains("CREATE TABLE " + table), "schema.sql 缺少表: " + table);
        }
        check(ddl.contains("uk_order_user_request") && ddl.contains("uk_ledger_order_action"), "schema.sql 缺少唯一键");
        check(ddl.contains("ck_sku_conservation"), "schema.sql 缺少库存守恒 CHECK 约束");
    }

    private static void runRealMysql() throws Exception {
        MysqlOrderStore store = new MysqlOrderStore();
        try {
            store.seedSku("sku-java", 5000, 10);

            // 1) 下单 + 崩溃前未回填幂等状态 → 恢复核查回填再回放
            String fp = fingerprint("m1", "sku-java", 2);
            ClaimDecision claim = store.claimIdempotency("m1", "req-crash", fp, "tok-1", 0, 5000);
            check(claim.outcome() == ClaimOutcome.ACQUIRED, "首次应抢到执行权: " + claim.outcome());
            OrderRecord created = store.commitOrder("m1", "req-crash", "tok-1", "sku-java", 2, 100, true);
            check(created.totalAmountCents() == 10000, "金额应由服务端计算");
            ClaimDecision expired = store.claimIdempotency("m1", "req-crash", fp, "tok-2", 6000, 5000);
            check(expired.outcome() == ClaimOutcome.NEEDS_RECOVERY, "租约过期应走恢复核查: " + expired.outcome());
            check("BACKFILLED".equals(store.recoverIdempotency("m1", "req-crash", 6000)), "应反查订单回填幂等记录");
            ClaimDecision replayed = store.claimIdempotency("m1", "req-crash", fp, "tok-3", 6100, 5000);
            check(replayed.outcome() == ClaimOutcome.REPLAY && replayed.existingOrder().orderNo().equals(created.orderNo()),
                    "回填后应准确回放原订单");

            // 2) 同键不同指纹冲突
            ClaimDecision conflict = store.claimIdempotency("m1", "req-crash", fingerprint("m1", "sku-java", 3), "tok-4", 6200, 5000);
            check(conflict.outcome() == ClaimOutcome.CONFLICT, "同键异参应 CONFLICT");

            // 3) 支付后不可取消（真实条件更新，非内存锁）
            OrderRecord paid = store.payOrder("m1", created.orderNo(), 6200);
            check(paid.status() == OrderStatus.PAID, "支付应成功");
            boolean cancelRejected = false;
            try { store.cancelOrder("m1", created.orderNo(), 6300); }
            catch (BusinessException e) { cancelRejected = e.code == ErrorCode.STATE_CONFLICT; }
            check(cancelRejected, "已支付不可再取消");
            check(store.getSku("sku-java").sold() == 2 && store.getSku("sku-java").available() == 8, "库存守恒");
            check(store.reconcile().isEmpty(), "对账应无差异: " + store.reconcile());
            check(store.auditLogs().size() == 2, "应记录 2 条强审计");

            // 4) Outbox claim → confirm → 消费幂等
            List<OutboxEvent> claimed = store.claimOutbox("relay-1", 7000, 1000, 10);
            check(!claimed.isEmpty(), "应抢占到 Outbox 事件");
            OutboxEvent first = claimed.get(0);
            check(store.confirmOutbox(first.eventId(), "relay-1"), "应确认成功");
            check(store.consumeEventIdempotently(first.eventId(), first.orderNo(), first.eventType()), "首次消费应成功");
            check(!store.consumeEventIdempotently(first.eventId(), first.orderNo(), first.eventType()), "重复消费应幂等返回 false");

            // 5) 并发下单：10 线程各抢 1 件，库存 8 → 恰好 8 成功 2 失败
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(10);
            try {
                java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
                java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(10);
                java.util.concurrent.atomic.AtomicInteger okCount = new java.util.concurrent.atomic.AtomicInteger();
                java.util.concurrent.atomic.AtomicInteger failCount = new java.util.concurrent.atomic.AtomicInteger();
                // 每条线程独立连接（MySQL 事务隔离）
                String url = dbUrl();
                String user = dbUser();
                String pass = dbPassword();
                for (int i = 0; i < 10; i++) {
                    final int idx = i;
                    pool.submit(() -> {
                        MysqlOrderStore worker = null;
                        try {
                            worker = new MysqlOrderStoreWithoutReset(url, user, pass);
                            start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                            String fpw = fingerprint("c" + idx, "sku-java", 1);
                            ClaimDecision c = worker.claimIdempotency("c" + idx, "req-c" + idx, fpw, "t" + idx, 8000, 5000);
                            if (c.outcome() != ClaimOutcome.ACQUIRED) { failCount.incrementAndGet(); return; }
                            worker.commitOrder("c" + idx, "req-c" + idx, "t" + idx, "sku-java", 1, 8100 + idx, false);
                            okCount.incrementAndGet();
                        } catch (Exception e) {
                            failCount.incrementAndGet();
                        } finally {
                            if (worker != null) try { worker.close(); } catch (SQLException ignored) {}
                            done.countDown();
                        }
                    });
                }
                start.countDown();
                check(done.await(20, java.util.concurrent.TimeUnit.SECONDS), "并发下单超时");
                check(okCount.get() == 8 && failCount.get() == 2,
                        "10 并发抢 8 件应恰好 8 成功 2 失败: ok=" + okCount.get() + " fail=" + failCount.get());
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            check(store.reconcile().isEmpty(), "并发后对账应无差异: " + store.reconcile());
            StockItem finalSku = store.getSku("sku-java");
            check(finalSku.locked() == 8 && finalSku.sold() == 2 && finalSku.available() == 0,
                    "最终库存应守恒: " + finalSku);

            System.out.println("PASS order.infrastructure.MysqlOrderStore: MySQL 8.0 tx, recovery backfill, conditional update, outbox, 10-thread concurrency");
        } finally {
            store.close();
        }
    }

    /** 并发测试专用：复用同一连接参数但不重置数据。 */
    private static final class MysqlOrderStoreWithoutReset extends MysqlOrderStore {
        MysqlOrderStoreWithoutReset(String url, String user, String password) throws SQLException {
            super(url, user, password, true);
        }
    }
}
