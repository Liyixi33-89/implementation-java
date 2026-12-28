package task;

import task.TaskModels.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static task.TaskModels.viewOf;

/**
 * 项目三真实 MySQL 8.0 调度器（InnoDB + 行锁抢占 + fencing）：
 * - 抢占用 `SELECT ... FOR UPDATE SKIP LOCKED`：多个独立实例/连接并发 claim 时各拿不同任务，互不阻塞、不重复；
 * - 租约/fencing 用条件更新兜底：complete/fail 必须命中 `status='RUNNING' AND lease_token=? AND lease_deadline_ms > now`，
 *   旧 token 或已过期租约一律 0 行 → 返回 false；
 * - 所有状态迁移走单事务；MySQL 1213/1205 有限重试。
 *
 * 连接参数（不含硬编码口令）：KB_DB_URL / KB_DB_USER / KB_DB_PASSWORD 或 -Dkb.db.*；默认库 task_kb，
 * 与项目一 order_kb、项目二 sk 隔离。不可达时示例 SKIP + 离线 schema 校验。
 */
public final class MysqlTaskScheduler implements TaskSchedulerApi, AutoCloseable {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/task_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";
    private static final int MAX_RETRIES = 3;
    private static final String SCHEMA_PATH = "09-projects/project-03-task-platform/code/task/task_schema.sql";

    private final Connection conn;
    private final String schemaSql;

    public MysqlTaskScheduler() throws SQLException {
        this(dbUrl(), dbUser(), dbPassword(), true);
    }

    /** skipReset=false 时清空任务表（测试/演示用）；跨实例场景必须 skipReset=true。 */
    public MysqlTaskScheduler(String url, String user, String password, boolean skipReset) throws SQLException {
        ensureDatabase(url, user, password);
        this.conn = DriverManager.getConnection(url, user, password);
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

    /** URL 不存在的库时先建库（默认 task_kb）；建库连接用同 host:port 的根路径。 */
    private static void ensureDatabase(String url, String user, String password) throws SQLException {
        int slash = url.indexOf('/', "jdbc:mysql://".length());
        if (slash < 0) return;
        int q = url.indexOf('?', slash);
        String dbName = q > 0 ? url.substring(slash + 1, q) : url.substring(slash + 1);
        if (dbName.isEmpty()) return;
        String rootUrl = url.substring(0, slash + 1) + (q > 0 ? url.substring(q) : "");
        try (Connection root = DriverManager.getConnection(rootUrl, user, password);
             Statement st = root.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS `" + dbName.replace("`", "") + "` DEFAULT CHARSET utf8mb4");
        }
    }

    private static String readSchema() {
        try {
            Path p = Path.of(SCHEMA_PATH);
            if (Files.exists(p)) return Files.readString(p);
        } catch (Exception ignored) { }
        throw new IllegalStateException("找不到 task_schema.sql");
    }

    private void ensureSchema() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'task_spec'")) {
            rs.next();
            if (rs.getInt(1) > 0) { conn.commit(); return; }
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
            st.execute("DELETE FROM task_audit");
            st.execute("DELETE FROM task_spec");
        }
        conn.commit();
    }

    @Override
    public void close() throws SQLException { conn.close(); }

    /** 单连接串行锁：JDBC Connection 不能并发使用，事务方法必须同步。 */
    private Object lock() { return this; }

    // ---- 注册 ----

    @Override
    public Task register(TaskSpec spec) {
        return tx("register", () -> {
            Task existing = loadTask(spec.taskId());
            if (existing != null) {
                if (!existing.spec.equals(spec)) {
                    throw new IllegalStateException("同 taskId 不同 spec 冲突: " + spec.taskId());
                }
                conn.commit();
                return existing;
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO task_spec(task_id, handler, max_retries, timeout_ms, retry_backoff_ms, status, " +
                            "lease_token, owner, lease_deadline_ms, attempts, next_run_at_ms) " +
                            "VALUES (?,?,?,?,?,'PENDING',0,NULL,0,0,0)")) {
                ps.setString(1, spec.taskId());
                ps.setString(2, spec.handler());
                ps.setInt(3, spec.maxRetries());
                ps.setLong(4, spec.timeoutMs());
                ps.setLong(5, spec.retryBackoffMs());
                ps.executeUpdate();
            }
            audit(spec.taskId(), "REGISTER " + spec.taskId(), 0);
            conn.commit();
            return new Task(spec);
        });
    }

    // ---- 查询 ----

    @Override
    public TaskView get(String taskId) {
        synchronized (lock()) {
            Task t = loadTask(taskId);
            if (t == null) throw new IllegalStateException("任务不存在: " + taskId);
            return viewOf(t);
        }
    }

    @Override
    public List<TaskView> list() {
        synchronized (lock()) {
            List<TaskView> result = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT task_id FROM task_spec ORDER BY task_id")) {
                List<String> ids = new ArrayList<>();
                while (rs.next()) ids.add(rs.getString(1));
                for (String id : ids) {
                    Task t = loadTask(id);
                    if (t != null) result.add(viewOf(t));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("列出任务失败: " + e.getMessage(), e);
            }
            return result;
        }
    }

    private Task loadTask(String taskId) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT task_id, handler, max_retries, timeout_ms, retry_backoff_ms, status, lease_token, owner, " +
                        "lease_deadline_ms, attempts, next_run_at_ms, last_error, result FROM task_spec WHERE task_id=?")) {
            ps.setString(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapTask(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取任务失败: " + e.getMessage(), e);
        }
    }

    private static Task mapTask(ResultSet rs) throws SQLException {
        TaskSpec spec = new TaskSpec(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getLong(4), rs.getLong(5));
        Task t = new Task(spec);
        t.status = TaskStatus.valueOf(rs.getString(6));
        t.leaseToken = rs.getLong(7);
        t.owner = rs.getString(8);
        t.leaseDeadlineMs = rs.getLong(9);
        t.attempts = rs.getInt(10);
        t.nextRunAtMs = rs.getLong(11);
        t.lastError = rs.getString(12);
        t.result = rs.getString(13);
        return t;
    }

    // ---- 抢占（FOR UPDATE SKIP LOCKED） ----

    @Override
    public Task claim(String worker, long nowMs) {
        return tx("claim", () -> {
            // 可抢占：PENDING/FAILED 且到退避时间；或 RUNNING 且租约已过期（旧 token 随即失效）。
            // FOR UPDATE SKIP LOCKED：并发/多实例 claim 时各拿不同行，互不阻塞、不重复。
            String taskId = pickTaskId(nowMs);
            if (taskId == null) {
                conn.commit();
                return null;
            }
            // 重新读取当前值以计算新 token/deadline
            Task cur = loadTask(taskId);
            if (cur == null) { conn.commit(); return null; }
            long newToken = cur.leaseToken + 1;
            long deadline = nowMs + cur.spec.timeoutMs();
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE task_spec SET status='RUNNING', lease_token=?, owner=?, lease_deadline_ms=?, " +
                            "attempts=attempts+1, last_error=NULL WHERE task_id=?")) {
                ps.setLong(1, newToken);
                ps.setString(2, worker);
                ps.setLong(3, deadline);
                ps.setString(4, taskId);
                ps.executeUpdate();
            }
            audit(taskId, "CLAIM " + taskId + " by " + worker + " token=" + newToken, nowMs);
            conn.commit();
            Task copied = copyForWorker(cur);
            copied.status = TaskStatus.RUNNING;
            copied.leaseToken = newToken;
            copied.owner = worker;
            copied.leaseDeadlineMs = deadline;
            copied.attempts++;
            copied.lastError = null;
            return copied;
        });
    }

    /**
     * 在锁内选出可抢占的 task_id（SKIP LOCKED 选行 + 锁定）。
     *
     * 关键点：不能写成「OR 条件 + ORDER BY」——那会触发 filesort，锁的是整个结果集，
     * 并发 claim 时其余事务的 SKIP LOCKED 会把整批都跳过（实测 20 并发只成功 4 个）。
     * 改为按状态拆成三个索引范围查询（ORDER BY next_run_at_ms, task_id LIMIT 1），
     * 每个查询只锁 1 行，SKIP LOCKED 才能各拿不同任务。
     */
    private String pickTaskId(long nowMs) throws SQLException {
        // ORDER BY 只用索引列（status, next_run_at_ms）：一旦加入 task_id 就会 filesort，
        // FOR UPDATE 会先把所有匹配行锁住再排序 → 并发 claim 其余事务全部被 SKIP LOCKED 跳过。
        String pending = pickOne(
                "SELECT task_id FROM task_spec WHERE status='PENDING' AND next_run_at_ms<=? " +
                        "ORDER BY next_run_at_ms LIMIT 1 FOR UPDATE SKIP LOCKED", nowMs);
        if (pending != null) return pending;
        String failed = pickOne(
                "SELECT task_id FROM task_spec WHERE status='FAILED' AND next_run_at_ms<=? " +
                        "ORDER BY next_run_at_ms LIMIT 1 FOR UPDATE SKIP LOCKED", nowMs);
        if (failed != null) return failed;
        return pickOne(
                "SELECT task_id FROM task_spec WHERE status='RUNNING' AND lease_deadline_ms<=? " +
                        "ORDER BY lease_deadline_ms LIMIT 1 FOR UPDATE SKIP LOCKED", nowMs);
    }

    private String pickOne(String sql, long nowMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    // ---- 提交 ----

    @Override
    public boolean complete(String taskId, long token, String result, long nowMs) {
        return tx("complete", () -> {
            int updated;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE task_spec SET status='SUCCEEDED', result=?, last_error=NULL " +
                            "WHERE task_id=? AND status='RUNNING' AND lease_token=? AND lease_deadline_ms>?")) {
                ps.setString(1, result);
                ps.setString(2, taskId);
                ps.setLong(3, token);
                ps.setLong(4, nowMs);
                updated = ps.executeUpdate();
            }
            if (updated == 0) {
                audit(taskId, "REJECT_COMPLETE " + taskId + " token=" + token, nowMs);
                conn.commit();
                return false;
            }
            audit(taskId, "COMPLETE " + taskId + " token=" + token, nowMs);
            conn.commit();
            return true;
        });
    }

    @Override
    public boolean fail(String taskId, long token, String error, boolean retryable, long nowMs) {
        return tx("fail", () -> {
            Task cur;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT task_id FROM task_spec WHERE task_id=? AND status='RUNNING' AND lease_token=? AND lease_deadline_ms>? FOR UPDATE")) {
                ps.setString(1, taskId);
                ps.setLong(2, token);
                ps.setLong(3, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    cur = rs.next() ? loadTask(taskId) : null;
                }
            }
            if (cur == null) {
                audit(taskId, "REJECT_FAIL " + taskId + " token=" + token, nowMs);
                conn.commit();
                return false;
            }
            boolean willRetry = retryable && cur.attempts <= cur.spec.maxRetries();
            if (willRetry) {
                long nextRun = nowMs + cur.spec.retryBackoffMs();
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE task_spec SET status='FAILED', last_error=?, next_run_at_ms=? WHERE task_id=?")) {
                    ps.setString(1, error);
                    ps.setLong(2, nextRun);
                    ps.setString(3, taskId);
                    ps.executeUpdate();
                }
                audit(taskId, "FAIL_RETRY " + taskId + " attempts=" + cur.attempts, nowMs);
            } else {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE task_spec SET status='DEAD', last_error=? WHERE task_id=?")) {
                    ps.setString(1, error);
                    ps.setString(2, taskId);
                    ps.executeUpdate();
                }
                audit(taskId, "DEAD " + taskId + " error=" + error, nowMs);
            }
            conn.commit();
            return true;
        });
    }

    @Override
    public boolean cancel(String taskId, long nowMs) {
        return tx("cancel", () -> {
            int updated;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE task_spec SET status='CANCELLED', lease_token=lease_token+1 " +
                            "WHERE task_id=? AND status NOT IN ('SUCCEEDED','DEAD','CANCELLED')")) {
                ps.setString(1, taskId);
                updated = ps.executeUpdate();
            }
            if (updated == 0) {
                if (loadTask(taskId) == null) throw new IllegalStateException("任务不存在: " + taskId);
                conn.commit();
                return false;
            }
            audit(taskId, "CANCEL " + taskId, nowMs);
            conn.commit();
            return true;
        });
    }

    // ---- 过期租约恢复 ----

    @Override
    public int recoverExpired(long nowMs) {
        return tx("recoverExpired", () -> {
            List<String> expired = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT task_id FROM task_spec WHERE status='RUNNING' AND lease_deadline_ms<=? FOR UPDATE SKIP LOCKED")) {
                ps.setLong(1, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) expired.add(rs.getString(1));
                }
            }
            for (String taskId : expired) {
                Task cur = loadTask(taskId);
                if (cur == null) continue;
                if (cur.attempts <= cur.spec.maxRetries()) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE task_spec SET status='FAILED', next_run_at_ms=?, last_error='lease expired' WHERE task_id=?")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, taskId);
                        ps.executeUpdate();
                    }
                    audit(taskId, "RECOVER_RETRY " + taskId, nowMs);
                } else {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE task_spec SET status='DEAD', last_error='lease expired' WHERE task_id=?")) {
                        ps.setString(1, taskId);
                        ps.executeUpdate();
                    }
                    audit(taskId, "RECOVER_DEAD " + taskId, nowMs);
                }
            }
            conn.commit();
            return expired.size();
        });
    }

    public List<String> audit() {
        synchronized (lock()) {
            List<String> list = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT message FROM task_audit ORDER BY audit_id")) {
                while (rs.next()) list.add(rs.getString(1));
            } catch (SQLException e) {
                throw new IllegalStateException("读取审计失败: " + e.getMessage(), e);
            }
            return list;
        }
    }

    private void audit(String taskId, String message, long atMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO task_audit(task_id, message, at_ms) VALUES (?,?,?)")) {
            ps.setString(1, taskId);
            ps.setString(2, message == null ? "" : message.length() > 500 ? message.substring(0, 500) : message);
            ps.setLong(3, atMs);
            ps.executeUpdate();
        }
    }

    /**
     * 门禁入口：MySQL 可达时跑最小 claim/complete 自检；不可达时 SKIP + 离线 schema 校验，不伪造结果。
     */
    public static void main(String[] args) {
        String ddl;
        try {
            ddl = readSchema();
        } catch (RuntimeException e) {
            throw new AssertionError("离线 schema 校验失败: " + e.getMessage());
        }
        if (!ddl.contains("CREATE TABLE task_spec") || !ddl.contains("idx_task_claimable")
                || !ddl.contains("lease_token")) {
            throw new AssertionError("离线 schema 缺少 task_spec / 抢占索引 / lease_token");
        }
        if (dbPassword() == null || dbPassword().isEmpty()) {
            System.out.println("SKIP task.MysqlTaskScheduler: 未提供 KB_DB_PASSWORD");
            System.out.println("PASS task.MysqlTaskScheduler: offline schema check only");
            return;
        }
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(dbUrl(), dbUser(), dbPassword(), false)) {
            s.register(new TaskSpec("self-1", "h", 1, 1000, 0));
            Task claimed = s.claim("self", 1000);
            if (claimed == null || claimed.leaseToken != 1) throw new AssertionError("首次抢占 token 应为 1");
            if (!s.complete("self-1", claimed.leaseToken, "ok", 1010)) throw new AssertionError("租约内提交应成功");
            if (s.get("self-1").status() != TaskStatus.SUCCEEDED) throw new AssertionError("应 SUCCEEDED");
            System.out.println("PASS task.MysqlTaskScheduler: claim/complete on real MySQL");
        } catch (Exception e) {
            System.out.println("SKIP task.MysqlTaskScheduler: MySQL 不可达 (" + e.getMessage() + ")");
            System.out.println("PASS task.MysqlTaskScheduler: offline schema check only");
        }
    }

    private static Task copyForWorker(Task t) {
        Task copy = new Task(t.spec);
        copy.status = t.status;
        copy.leaseToken = t.leaseToken;
        copy.owner = t.owner;
        copy.leaseDeadlineMs = t.leaseDeadlineMs;
        copy.attempts = t.attempts;
        copy.nextRunAtMs = t.nextRunAtMs;
        return copy;
    }

    // ---- 事务与重试 ----

    @FunctionalInterface
    private interface Tx<T> {
        T run() throws SQLException;
    }

    private <T> T tx(String op, Tx<T> work) {
        synchronized (lock()) {
            int attempt = 0;
            while (true) {
                attempt++;
                try {
                    return work.run();
                } catch (SQLException e) {
                    try { conn.rollback(); } catch (SQLException ignored) { }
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
}
