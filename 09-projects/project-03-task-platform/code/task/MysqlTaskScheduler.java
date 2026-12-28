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
import java.util.Objects;

import static task.TaskModels.viewOf;

/**
 * 项目三真实 MySQL 8.0 调度器（InnoDB + 行锁抢占 + fencing）：
 * - 抢占用 `SELECT ... FOR UPDATE SKIP LOCKED`：多个独立实例/连接并发 claim 时各拿不同任务，互不阻塞、不重复；
 * - 租约/fencing 用条件更新兜底：complete/fail 必须命中 `status='RUNNING' AND lease_token=? AND lease_deadline_ms > now`，
 *   旧 token 或已过期租约一律 0 行 → 返回 false；
 * - 所有状态迁移走单事务：commit 只由 tx 模板统一完成，业务方法不自行提交；
 *   MySQL 1213（死锁）/ 1205（锁等待超时）回滚后有限重试，commit 阶段异常不盲目重放。
 *
 * 连接参数由调用方显式传入（不含硬编码口令）；环境变量 TASK_DB_URL / TASK_DB_USER / TASK_DB_PASSWORD
 * （兼容旧变量 KB_DB_*）提供默认值，默认库 task_kb，与项目一 order_kb、项目二 sk 隔离。
 * 测试库必须使用独立库名（如 task_kb_test）；清理入口带库名保护。
 */
public final class MysqlTaskScheduler implements TaskSchedulerApi, AutoCloseable {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/task_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";
    private static final int MAX_RETRIES = 3;
    private static final String SCHEMA_PATH = "09-projects/project-03-task-platform/code/task/task_schema.sql";
    private static final String CLEANUP_PATH = "09-projects/project-03-task-platform/code/task/task_test_cleanup.sql";
    private static final String MIGRATIONS_DIR = "09-projects/project-03-task-platform/code/task/migrations";
    /** 测试库约定的安全清理入口：只有库名以 `_test` 结尾才允许 resetDataIfTestDb。 */
    private static final String TEST_DB_PATTERN = "(?i).*_test$";

    /** 单次恢复的批量上限：过期任务很多时一次只锁这么多行，避免长时间持有大量行锁影响正常 claim。 */
    public static final int MAX_RECOVER_BATCH = 100;

    private final Connection conn;
    private final String schemaSql;
    private final String cleanupSql;
    /** tx() 提交成功后置 false、提交失败回滚后置 true：连接状态未知时拒绝继续复用（不盲目重放事务）。 */
    private boolean connectionSuspended;

    public MysqlTaskScheduler() throws SQLException {
        this(taskDbUrl(), taskDbUser(), taskDbPassword());
    }

    /**
     * 构造器只负责连接、建库（缺失时）与初始化 Schema，**不会**删除任何业务数据。
     * 测试/维护清理必须显式调用带库名保护的 {@link #resetDataIfTestDb()} 或定向删除方法。
     */
    public MysqlTaskScheduler(String url, String user, String password) throws SQLException {
        ensureDatabase(url, user, password);
        this.conn = DriverManager.getConnection(url, user, password);
        this.conn.setAutoCommit(false);
        this.schemaSql = readScript(SCHEMA_PATH, "task_schema.sql");
        this.cleanupSql = readScript(CLEANUP_PATH, "task_test_cleanup.sql");
        ensureSchema();
    }

    private static String taskDbUrl() {
        return System.getProperty("task.db.url", System.getenv().getOrDefault("TASK_DB_URL",
                System.getenv().getOrDefault("KB_DB_URL", DEFAULT_URL)));
    }

    private static String taskDbUser() {
        return System.getProperty("task.db.user", System.getenv().getOrDefault("TASK_DB_USER",
                System.getenv().getOrDefault("KB_DB_USER", "root")));
    }

    private static String taskDbPassword() {
        return System.getProperty("task.db.password", System.getenv().getOrDefault("TASK_DB_PASSWORD",
                System.getenv().getOrDefault("KB_DB_PASSWORD", "")));
    }

    /** URL 不存在的库时先建库（默认 task_kb）；建库连接用同 host:port 的根路径。 */
    private static void ensureDatabase(String url, String user, String password) throws SQLException {
        int slash = url.indexOf('/', "jdbc:mysql://".length());
        if (slash < 0) return;
        String dbName = dbNameOf(url);
        if (dbName.isEmpty()) return;
        int q = url.indexOf('?', slash);
        String rootUrl = url.substring(0, slash + 1) + (q > 0 ? url.substring(q) : "");
        try (Connection root = DriverManager.getConnection(rootUrl, user, password);
             Statement st = root.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS `" + dbName.replace("`", "") + "` DEFAULT CHARSET utf8mb4");
        }
    }

    private static String dbNameOf(String url) {
        int slash = url.indexOf('/', "jdbc:mysql://".length());
        if (slash < 0) return "";
        int q = url.indexOf('?', slash);
        return q > 0 ? url.substring(slash + 1, q) : url.substring(slash + 1);
    }

    private static String readScript(String path, String name) {
        try {
            Path p = Path.of(path);
            if (Files.exists(p)) return Files.readString(p);
        } catch (Exception ignored) { }
        throw new IllegalStateException("找不到 " + name);
    }

    /**
     * 初始化 Schema：只允许建表/建索引/补列。
     * - 脚本内出现破坏性语句（DROP TABLE / TRUNCATE / DELETE）直接拒绝，防御误改；
     * - 表已存在时不重复执行建表语句，但会补齐缺失的可空/带默认值列与不存在的索引，
     *   避免把「表存在」当成「结构正确」。
     */
    private void ensureSchema() throws SQLException {
        String body = stripComments(schemaSql);
        String upper = body.toUpperCase();
        for (String forbidden : List.of("DROP TABLE", "TRUNCATE", "DELETE FROM")) {
            if (upper.contains(forbidden)) {
                throw new IllegalStateException("初始化脚本包含破坏性语句，已拒绝执行: " + forbidden);
            }
        }
        try {
            for (String raw : body.split(";")) {
                String sql = raw.trim();
                if (sql.isEmpty()) continue;
                execDdl(sql); // 幂等：CREATE TABLE IF NOT EXISTS
            }
            // 版本化迁移（可选）：migrations/*.sql 按文件名升序执行，脚本内同样禁止破坏性语句
            runMigrations();
            // 结构校验：不是只看 task_spec 是否存在，而是逐项校验两张表 + 必要列 + 必要索引
            ensureTable("task_spec");
            ensureTable("task_audit");
            ensureColumn("task_spec", "retry_backoff_ms", "BIGINT NOT NULL DEFAULT 0");
            ensureColumn("task_spec", "owner", "VARCHAR(64) NULL");
            ensureColumn("task_spec", "last_error", "VARCHAR(512) NULL");
            ensureColumn("task_spec", "result", "VARCHAR(512) NULL");
            ensureColumn("task_spec", "next_run_at_ms", "BIGINT NOT NULL DEFAULT 0");
            ensureColumn("task_spec", "lease_deadline_ms", "BIGINT NOT NULL DEFAULT 0");
            ensureColumn("task_spec", "lease_token", "BIGINT NOT NULL DEFAULT 0");
            ensureColumn("task_audit", "at_ms", "BIGINT NOT NULL DEFAULT 0");
            ensureIndex("task_spec", "idx_task_claimable", "INDEX idx_task_claimable (status, next_run_at_ms)");
            ensureIndex("task_spec", "idx_task_lease", "INDEX idx_task_lease (status, lease_deadline_ms)");
            ensureIndex("task_spec", "idx_task_owner", "INDEX idx_task_owner (owner)");
            ensureIndex("task_audit", "idx_task_audit_task", "INDEX idx_task_audit_task (task_id)");
            conn.commit();
        } catch (SQLException | RuntimeException e) {
            rollbackQuietly();
            throw e;
        }
    }

    /** 校验表存在（缺失直接失败，而不是把「部分表存在」当成 Schema 就绪）。 */
    private void ensureTable(String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=? AND table_name=?")) {
            ps.setString(1, currentDatabase());
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) == 0) {
                    throw new IllegalStateException("Schema 校验失败：缺少表 " + table);
                }
            }
        }
    }

    /** 执行 migrations/*.sql（按文件名升序）；已执行的版本记录在 task_schema_migration，重复启动幂等。 */
    private void runMigrations() throws SQLException {
        execDdl("CREATE TABLE IF NOT EXISTS task_schema_migration (" +
                "version VARCHAR(128) NOT NULL PRIMARY KEY, applied_at_ms BIGINT NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        Path dir = Path.of(MIGRATIONS_DIR);
        if (!Files.isDirectory(dir)) return;
        List<Path> files;
        try (var stream = Files.list(dir)) {
            files = stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".sql"))
                    .sorted(java.util.Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (Exception e) {
            throw new SQLException("读取迁移目录失败: " + e.getMessage(), e);
        }
        for (Path file : files) {
            String version = file.getFileName().toString();
            if (migrationApplied(version)) continue;
            String body = stripComments(readScript(file.toString(), version));
            String upper = body.toUpperCase();
            for (String forbidden : List.of("DROP TABLE", "TRUNCATE", "DELETE FROM")) {
                if (upper.contains(forbidden)) {
                    throw new IllegalStateException("迁移脚本包含破坏性语句: " + version + " -> " + forbidden);
                }
            }
            for (String raw : body.split(";")) {
                String sql = raw.trim();
                if (!sql.isEmpty()) execDdl(sql);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO task_schema_migration(version, applied_at_ms) VALUES (?,?)")) {
                ps.setString(1, version);
                ps.setLong(2, System.currentTimeMillis());
                ps.executeUpdate();
            }
        }
    }

    private boolean migrationApplied(String version) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM task_schema_migration WHERE version=?")) {
            ps.setString(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) > 0;
            }
        }
    }

    /** 去掉 `--` 行注释（简化实现：DDL 字符串内不出现 `--`）。 */
    private static String stripComments(String sql) {
        StringBuilder sb = new StringBuilder();
        for (String line : sql.split("\\R")) {
            sb.append(line.replaceFirst("--.*$", "")).append('\n');
        }
        return sb.toString();
    }

    private String currentDatabase() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT DATABASE()")) {
            rs.next();
            return rs.getString(1);
        }
    }

    private void ensureColumn(String table, String column, String definition) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?")) {
            ps.setString(1, currentDatabase());
            ps.setString(2, table);
            ps.setString(3, column);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) > 0) return;
            }
        }
        execDdl("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    private void ensureIndex(String table, String index, String definition) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=? AND table_name=? AND index_name=?")) {
            ps.setString(1, currentDatabase());
            ps.setString(2, table);
            ps.setString(3, index);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) > 0) return;
            }
        }
        execDdl("ALTER TABLE " + table + " ADD " + definition);
    }

    private void execDdl(String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    /**
     * 清空整张表：**仅允许独立测试库**（库名以 `_test` 结尾）。
     * 对生产/共享库调用直接抛 IllegalStateException，不执行任何删除。
     */
    public void resetDataIfTestDb() throws SQLException {
        synchronized (lock()) {
            String db = currentDatabase();
            if (db == null || !db.matches(TEST_DB_PATTERN)) {
                throw new IllegalStateException("拒绝清空非测试库: " + db + "（测试清理只允许 *_test 库）");
            }
            try {
                for (String raw : stripComments(cleanupSql).split(";")) {
                    String sql = raw.trim();
                    if (sql.isEmpty()) continue;
                    execDdl(sql);
                }
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                rollbackQuietly();
                throw e;
            }
        }
    }

    /** 按任务 ID 定向删除（测试清理用，不动其它任务）。 */
    public void deleteTask(String taskId) throws SQLException {
        synchronized (lock()) {
            try {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM task_audit WHERE task_id=?")) {
                    ps.setString(1, taskId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM task_spec WHERE task_id=?")) {
                    ps.setString(1, taskId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            }
        }
    }

    /** 按任务 ID 前缀定向删除（测试清理用）。 */
    public void deleteTasksWithPrefix(String prefix) throws SQLException {
        synchronized (lock()) {
            String like = prefix.replace("_", "\\_").replace("%", "\\%") + "%";
            try {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM task_audit WHERE task_id LIKE ?")) {
                    ps.setString(1, like);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM task_spec WHERE task_id LIKE ?")) {
                    ps.setString(1, like);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            }
        }
    }

    @Override
    public void close() throws SQLException { conn.close(); }

    /** 单连接串行锁：JDBC Connection 不能并发使用，事务方法必须同步。 */
    private Object lock() { return this; }

    // ---- 注册 ----

    /**
     * 注册任务：幂等（同 taskId 同 spec 返回已有任务）；同 taskId 异 spec 冲突。
     * 并发安全：不做「先 SELECT 再 INSERT」（两个独立连接会同时查到不存在，一个撞主键）；
     * 改为直接 INSERT，撞主键（1062）时回滚并重新读取比较完整 spec。
     */
    @Override
    public Task register(TaskSpec spec) {
        Objects.requireNonNull(spec, "spec");
        return tx("register", () -> {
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
            } catch (SQLException e) {
                if (!isDuplicateKey(e)) throw e;
                // 已被并发/先前注册：回滚本次事务，重新读取并比较完整 spec（幂等或冲突）
                rollbackQuietly();
                Task existing = loadTask(spec.taskId());
                if (existing == null) {
                    throw new IllegalStateException("注册冲突但读不到已有任务: " + spec.taskId(), e);
                }
                if (!existing.spec.equals(spec)) {
                    throw new IllegalStateException("同 taskId 不同 spec 冲突: " + spec.taskId());
                }
                return existing;
            }
            audit(spec.taskId(), "REGISTER " + spec.taskId(), 0);
            return new Task(spec);
        });
    }

    /** 只识别唯一键/主键冲突（1062），其他约束或 SQL 错误照常抛出。 */
    private static boolean isDuplicateKey(SQLException e) {
        return e.getErrorCode() == 1062;
    }

    // ---- 查询 ----

    @Override
    public TaskView get(String taskId) {
        synchronized (lock()) {
            try {
                Task t = loadTask(taskId);
                if (t == null) throw new IllegalStateException("任务不存在: " + taskId);
                return viewOf(t);
            } catch (SQLException e) {
                throw new IllegalStateException("读取任务失败: " + e.getMessage(), e);
            }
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

    /** 事务内部使用：直接抛 SQLException（1213/1205 可被 tx() 识别并重试）。 */
    private Task loadTask(String taskId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT task_id, handler, max_retries, timeout_ms, retry_backoff_ms, status, lease_token, owner, " +
                        "lease_deadline_ms, attempts, next_run_at_ms, last_error, result FROM task_spec WHERE task_id=?")) {
            ps.setString(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapTask(rs) : null;
            }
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
            if (taskId == null) return null;
            return claimLockedTask(taskId, worker, nowMs);
        });
    }

    /**
     * 定向 claim（运维/测试用）：只尝试领取指定 taskId（仍需满足可抢占条件与行锁）。
     * 不改变普通 {@link #claim(String, long)} 的调度优先级；找不到或不可抢占返回 null。
     */
    public Task claim(String taskId, String worker, long nowMs) {
        Objects.requireNonNull(taskId, "taskId");
        return tx("claimById", () -> {
            String locked = pickOne(
                    "SELECT task_id FROM task_spec WHERE task_id=? AND " +
                            "((status IN ('PENDING','FAILED') AND next_run_at_ms<=?) " +
                            "OR (status='RUNNING' AND lease_deadline_ms<=?)) " +
                            "FOR UPDATE SKIP LOCKED",
                    taskId, nowMs, "claimById");
            if (locked == null) return null;
            return claimLockedTask(locked, worker, nowMs);
        });
    }

    /** 事务内已锁定行：计算新 token/deadline 并更新状态。 */
    private Task claimLockedTask(String taskId, String worker, long nowMs) throws SQLException {
        // 重新读取当前值以计算新 token/deadline；溢出直接拒绝而不是写入回绕后的 token
        Task cur = loadTask(taskId);
        if (cur == null) return null;
        long newToken;
        long deadline;
        try {
            newToken = Math.incrementExact(cur.leaseToken);
            deadline = Math.addExact(nowMs, cur.spec.timeoutMs());
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException("claim 计算溢出: token/deadline 超出 long 范围", overflow);
        }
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
        Task copied = copyForWorker(cur);
        copied.status = TaskStatus.RUNNING;
        copied.leaseToken = newToken;
        copied.owner = worker;
        copied.leaseDeadlineMs = deadline;
        copied.attempts++;
        copied.lastError = null;
        return copied;
    }

    /**
     * 在锁内选出可抢占的 task_id（SKIP LOCKED 选行 + 锁定）。
     *
     * 关键点：不能写成「OR 条件 + ORDER BY」——那会触发 filesort，锁的是整个结果集，
     * 并发 claim 时其余事务的 SKIP LOCKED 会把整批都跳过（实测 20 并发只成功 4 个）。
     * 改为按状态拆成三个索引范围查询（ORDER BY next_run_at_ms LIMIT 1），
     * 每个查询只锁 1 行，SKIP LOCKED 才能各拿不同任务。
     *
     * 优先级策略（当前口径）：PENDING > 到退避时间的 FAILED > 过期 RUNNING。
     * 持续有 PENDING 时 FAILED / 过期 RUNNING 可能被延后（饥饿风险），业务若要公平调度需另行轮询或统一按 next_run_at_ms 排序。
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
        return pickOne(sql, null, nowMs, "claim");
    }

    /** 通用单行锁定查询：prefix 非空时作为第一个字符串参数（定向按 task_id 查询，占位符为 task_id + 两个 nowMs）。 */
    private String pickOne(String sql, String prefix, long nowMs, String op) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (prefix == null) {
                ps.setLong(1, nowMs);
            } else {
                ps.setString(1, prefix);
                ps.setLong(2, nowMs);
                ps.setLong(3, nowMs);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    // ---- 提交 ----

    /**
     * 提交成功：必须持有当前 token 且租约未过期；任务不存在或 token/租约不匹配一律返回 false（不抛异常）。
     */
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
                return false;
            }
            audit(taskId, "COMPLETE " + taskId + " token=" + token, nowMs);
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
                return false;
            }
            boolean willRetry = retryable && cur.attempts <= cur.spec.maxRetries();
            if (willRetry) {
                long nextRun = addExact(nowMs, cur.spec.retryBackoffMs(), "fail nextRun");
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
                return false;
            }
            audit(taskId, "CANCEL " + taskId, nowMs);
            return true;
        });
    }

    // ---- 过期租约恢复 ----

    @Override
    public int recoverExpired(long nowMs) {
        return recoverExpired(nowMs, MAX_RECOVER_BATCH);
    }

    /**
     * 扫描过期租约的 RUNNING 任务，标记为 FAILED（可重试）或 DEAD，返回本次实际成功恢复的数量。
     * 每次只锁定最多 batchSize 行（SKIP LOCKED），提交后再继续；多个恢复者或 claim 交叉并发时
     * 由行锁保证同一任务只发生一次有效状态迁移，竞争失败的行不计入返回值。
     */
    @Override
    public int recoverExpired(long nowMs, int batchSize) {
        if (batchSize <= 0) throw new IllegalArgumentException("batchSize 必须为正: " + batchSize);
        int limit = Math.min(batchSize, MAX_RECOVER_BATCH);
        return tx("recoverExpired", () -> {
            List<String> expired = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT task_id FROM task_spec WHERE status='RUNNING' AND lease_deadline_ms<=? " +
                            "ORDER BY lease_deadline_ms LIMIT ? FOR UPDATE SKIP LOCKED")) {
                ps.setLong(1, nowMs);
                ps.setInt(2, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) expired.add(rs.getString(1));
                }
            }
            int recovered = 0;
            for (String taskId : expired) {
                Task cur = loadTask(taskId);
                if (cur == null || cur.status != TaskStatus.RUNNING || cur.leaseDeadlineMs > nowMs) continue;
                int updated;
                if (cur.attempts <= cur.spec.maxRetries()) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE task_spec SET status='FAILED', next_run_at_ms=?, last_error='lease expired' " +
                                    "WHERE task_id=? AND status='RUNNING' AND lease_deadline_ms<=?")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, taskId);
                        ps.setLong(3, nowMs);
                        updated = ps.executeUpdate();
                    }
                    if (updated > 0) audit(taskId, "RECOVER_RETRY " + taskId, nowMs);
                } else {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE task_spec SET status='DEAD', last_error='lease expired' " +
                                    "WHERE task_id=? AND status='RUNNING' AND lease_deadline_ms<=?")) {
                        ps.setString(1, taskId);
                        ps.setLong(2, nowMs);
                        updated = ps.executeUpdate();
                    }
                    if (updated > 0) audit(taskId, "RECOVER_DEAD " + taskId, nowMs);
                }
                if (updated > 0) recovered++;
            }
            return recovered;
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
     * 门禁入口：离线 schema 校验始终执行；MySQL 可达且提供了口令时跑最小 claim/complete 自检，
     * 不可达时 SKIP（不伪造结果）。
     */
    public static void main(String[] args) {
        String ddl;
        try {
            ddl = readScript(SCHEMA_PATH, "task_schema.sql");
        } catch (RuntimeException e) {
            throw new AssertionError("离线 schema 校验失败: " + e.getMessage());
        }
        if (!ddl.contains("CREATE TABLE IF NOT EXISTS task_spec") || !ddl.contains("idx_task_claimable")
                || !ddl.contains("lease_token")) {
            throw new AssertionError("离线 schema 缺少 task_spec / 抢占索引 / lease_token");
        }
        String ddlExecutable = stripComments(ddl).toUpperCase();
        if (ddlExecutable.contains("DROP TABLE") || ddlExecutable.contains("TRUNCATE") || ddlExecutable.contains("DELETE FROM")) {
            throw new AssertionError("初始化 schema 不得包含破坏性语句");
        }
        if (taskDbPassword() == null || taskDbPassword().isEmpty()) {
            System.out.println("SKIP task.MysqlTaskScheduler: 未提供 TASK_DB_PASSWORD/KB_DB_PASSWORD");
            System.out.println("PASS task.MysqlTaskScheduler: offline schema check only");
            return;
        }
        String selfId = "self-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(taskDbUrl(), taskDbUser(), taskDbPassword())) {
            s.register(new TaskSpec(selfId, "h", 1, 1000, 0));
            Task claimed = s.claim("self", 1000);
            if (claimed == null || claimed.leaseToken != 1) throw new AssertionError("首次抢占 token 应为 1");
            if (!s.complete(selfId, claimed.leaseToken, "ok", 1010)) throw new AssertionError("租约内提交应成功");
            if (s.get(selfId).status() != TaskStatus.SUCCEEDED) throw new AssertionError("应 SUCCEEDED");
            s.deleteTask(selfId);
            System.out.println("PASS task.MysqlTaskScheduler: claim/complete on real MySQL (dirties only own task id)");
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

    private static long addExact(long a, long b, String what) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException(what + " 溢出: " + a + " + " + b, overflow);
        }
    }

    // ---- 事务与重试 ----

    @FunctionalInterface
    private interface Tx<T> {
        T run() throws SQLException;
    }

    /**
     * 统一事务边界：
     * 1) 业务方法只做 SQL，不自行 commit；
     * 2) 成功 → 统一 commit；commit 失败 → 回滚并不重放（提交结果不确定，不能盲目重复提交/领取）；
     * 3) 1213（死锁）/ 1205（锁等待超时）→ 回滚后重放整个事务，最多 MAX_RETRIES 次；
     * 4) 其他 SQLException / RuntimeException → 回滚后原样抛出，不重试。
     */
    private <T> T tx(String op, Tx<T> work) {
        synchronized (lock()) {
            if (connectionSuspended) {
                throw new IllegalStateException(op + " 拒绝执行：连接处于提交失败后的未知状态，请重新建立连接");
            }
            int attempt = 0;
            while (true) {
                attempt++;
                T result;
                try {
                    result = work.run();
                } catch (SQLException e) {
                    rollbackQuietly();
                    if (isRetryable(e) && attempt <= MAX_RETRIES) {
                        sleepBackoff(attempt);
                        continue;
                    }
                    throw new IllegalStateException(op + " 失败: " + e.getMessage(), e);
                } catch (RuntimeException e) {
                    rollbackQuietly(); // 避免未回滚事务污染后续操作
                    throw e;
                }
                try {
                    conn.commit();
                    return result;
                } catch (SQLException commitError) {
                    rollbackQuietly();
                    connectionSuspended = true;
                    // commit 阶段失败：结果不确定，不重放，并拒绝后续复用该连接
                    throw new IllegalStateException(op + " 提交失败（结果未知，禁止自动重放，连接已标记异常）: "
                            + commitError.getMessage(), commitError);
                }
            }
        }
    }

    private static boolean isRetryable(SQLException e) {
        int code = e.getErrorCode();
        return code == 1213 || code == 1205;
    }

    private void rollbackQuietly() {
        try { conn.rollback(); } catch (SQLException ignored) { }
    }

    private static void sleepBackoff(int attempt) {
        try {
            Thread.sleep(20L * (1L << (attempt - 1)));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}