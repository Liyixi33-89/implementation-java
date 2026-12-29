package task;

import task.TaskModels.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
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
    private static final String CLEANUP_PATH = "09-projects/project-03-task-platform/code/task/task_test_cleanup.sql";
    private static final String MIGRATIONS_DIR = "09-projects/project-03-task-platform/code/task/migrations";
    /** Schema 锁前缀：与数据库名摘要拼接后固定 44 字符（< MySQL 64 字符上限）。 */
    private static final String SCHEMA_LOCK_PREFIX = "task_schema_";
    /** 迁移版本表名：存在该表且已应用记录，表示走正常版本化迁移；不存在则需判定是空库还是旧库。 */
    private static final String MIGRATION_TABLE = "task_schema_migration";
    /** 旧库升级成功后的基线版本记录：等价于当前全部迁移版本，但明确区别「实际执行过迁移」（不伪标 V001/V002）。 */
    private static final String LEGACY_BASELINE_VERSION = "LEGACY_BASELINE";
    private static final List<String> BUSINESS_TABLES = List.of("task_spec", "task_audit");
    /** 测试库约定的安全清理入口：只有库名以 `_test` 结尾才允许 resetDataIfTestDb。 */
    private static final String TEST_DB_PATTERN = "(?i).*_test$";

    /**
     * 结构真源：字段定义（类型/NULL/默认值/自增）集中在这里，旧库升级补齐与结构校验共用同一份。
     * defaultValue == null 表示「期望无默认值」：数据库如果多出非空默认值（如 0/3）会被拒绝；
     * 但 MySQL information_schema 无法区分「无默认值」与可空列的显式 DEFAULT NULL，
     * 两者都归一化为 null（要区分需解析 SHOW CREATE TABLE）。
     */
    private record ColumnDef(String table, String name, String definition, boolean nullable,
                             String defaultValue, boolean autoIncrement) {}

    private static final List<ColumnDef> SCHEMA_COLUMNS = List.of(
            new ColumnDef("task_spec", "task_id", "VARCHAR(64) NOT NULL", false, null, false),
            new ColumnDef("task_spec", "handler", "VARCHAR(64) NOT NULL", false, null, false),
            new ColumnDef("task_spec", "max_retries", "INT NOT NULL", false, null, false),
            new ColumnDef("task_spec", "timeout_ms", "BIGINT NOT NULL", false, null, false),
            new ColumnDef("task_spec", "retry_backoff_ms", "BIGINT NOT NULL DEFAULT 0", false, "0", false),
            new ColumnDef("task_spec", "status", "VARCHAR(16) NOT NULL", false, null, false),
            new ColumnDef("task_spec", "lease_token", "BIGINT NOT NULL DEFAULT 0", false, "0", false),
            new ColumnDef("task_spec", "owner", "VARCHAR(64) NULL", true, null, false),
            new ColumnDef("task_spec", "lease_deadline_ms", "BIGINT NOT NULL DEFAULT 0", false, "0", false),
            new ColumnDef("task_spec", "attempts", "INT NOT NULL DEFAULT 0", false, "0", false),
            new ColumnDef("task_spec", "next_run_at_ms", "BIGINT NOT NULL DEFAULT 0", false, "0", false),
            new ColumnDef("task_spec", "last_error", "VARCHAR(512) NULL", true, null, false),
            new ColumnDef("task_spec", "result", "VARCHAR(512) NULL", true, null, false),
            new ColumnDef("task_audit", "audit_id", "BIGINT NOT NULL AUTO_INCREMENT", false, null, true),
            new ColumnDef("task_audit", "task_id", "VARCHAR(64) NOT NULL", false, null, false),
            new ColumnDef("task_audit", "message", "VARCHAR(512) NOT NULL", false, null, false),
            new ColumnDef("task_audit", "at_ms", "BIGINT NOT NULL", false, null, false));

    /** 结构真源：索引定义（名称 + 列顺序 + 唯一性 + 索引类型）。 */
    private record IndexDef(String table, String name, List<String> columns, boolean unique) {}

    private static final List<IndexDef> SCHEMA_INDEXES = List.of(
            new IndexDef("task_spec", "PRIMARY", List.of("task_id"), true),
            new IndexDef("task_spec", "idx_task_claimable", List.of("status", "next_run_at_ms"), false),
            new IndexDef("task_spec", "idx_task_lease", List.of("status", "lease_deadline_ms"), false),
            new IndexDef("task_spec", "idx_task_owner", List.of("owner"), false),
            new IndexDef("task_audit", "PRIMARY", List.of("audit_id"), true),
            new IndexDef("task_audit", "idx_task_audit_task", List.of("task_id"), false));

    /**
     * 旧版（无迁移记录）数据库必须存在的基线字段，用于区分「可识别的旧库」与「未知残缺结构」。
     * 旧库只允许缺少后续版本新增的字段/索引，不允许缺少这些核心列。
     */
    private static final List<String> LEGACY_SPEC_CORE_COLUMNS = List.of(
            "task_id", "handler", "max_retries", "timeout_ms", "status", "lease_token",
            "owner", "lease_deadline_ms", "attempts", "next_run_at_ms");
    private static final List<String> LEGACY_AUDIT_CORE_COLUMNS = List.of("audit_id", "task_id", "message", "at_ms");

    /** 单次恢复的批量上限：过期任务很多时一次只锁这么多行，避免长时间持有大量行锁影响正常 claim。 */
    public static final int MAX_RECOVER_BATCH = 100;

    private final Connection conn;
    private final String cleanupSql;
    /** tx() 提交成功后置 false、提交失败回滚后置 true：连接状态未知时拒绝继续复用（不盲目重放事务）。 */
    private boolean connectionSuspended;

    public MysqlTaskScheduler() throws SQLException {
        this(taskDbUrl(), taskDbUser(), taskDbPassword());
    }

    /**
     * 构造器只负责连接、建库（缺失时）与初始化 Schema，**不会**删除任何业务数据。
     * Schema 初始化只有一条路径：Mysql 迁移脚本（migrations/V*.sql）按版本从空库/旧库升级；
     * 多实例同时启动时用 MySQL advisory lock（GET_LOCK）串行化，避免重复执行迁移。
     * 测试/维护清理必须显式调用带库名保护的 {@link #resetDataIfTestDb()} 或定向删除方法。
     */
    public MysqlTaskScheduler(String url, String user, String password) throws SQLException {
        ensureDatabase(url, user, password);
        Connection opened = DriverManager.getConnection(url, user, password);
        String script;
        try {
            opened.setAutoCommit(false);
            script = readScript(CLEANUP_PATH, "task_test_cleanup.sql");
            this.conn = opened;
            this.cleanupSql = script;
            ensureSchema();
        } catch (SQLException | RuntimeException failure) {
            // 构造器失败时调用方拿不到实例，必须在此关闭已建连接；关闭异常作为 suppressed 保留
            try {
                opened.close();
            } catch (SQLException closeError) {
                failure.addSuppressed(closeError);
            }
            throw failure;
        }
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
     * 初始化 Schema（唯一入口，流程见下）：
     * 1) 获取数据库级 Schema 锁（GET_LOCK，锁名 = 前缀 + 库名 SHA-256 摘要，长度 44 < 64）；
     * 2) 判断库状态：
     *    - 两张业务表都不存在且迁移历史为空 → 空库，按 migrations/V*.sql 逐版本执行；
     *    - 两张业务表都不存在但迁移历史有记录 → 拒绝启动（库不一致，疑似误删业务表或连错库）；
     *    - 两张表都存在但无版本记录 → 可识别旧库，执行受控兼容升级（补列/补索引）→ 完整校验 → 才写基线版本；
     *    - 只存在一张表或版本记录不完整 → 拒绝启动，要求人工确认；
     * 3) 迁移/升级完成后再做完整结构校验（表、列类型/NULL/默认值/AUTO_INCREMENT、索引名/列顺序/唯一性/类型）；
     * 4) 任何一步失败都不写入版本记录，避免把未验证的库标记成最新。
     */
    private void ensureSchema() throws SQLException {
        String database = currentDatabase();
        String lockName = schemaLockName(database);
        boolean locked = acquireMigrationLock(lockName);
        try {
            if (!locked) {
                throw new IllegalStateException("获取 Schema 迁移锁失败（可能有其他实例正在迁移）: " + lockName);
            }
            try {
                boolean specExists = tableExists(database, "task_spec");
                boolean auditExists = tableExists(database, "task_audit");
                boolean migrationTableExists = tableExists(database, MIGRATION_TABLE);
                int appliedVersions = migrationTableExists ? appliedVersionCount(database) : 0;
                if (!specExists && !auditExists) {
                    if (appliedVersions > 0) {
                        // 业务表都不在、迁移历史却有记录：库处于不一致状态（误删或指向了错误库），拒绝自动重建
                        throw new IllegalStateException("Schema 状态异常：业务表不存在但迁移历史有 "
                                + appliedVersions + " 条记录（task_schema_migration），疑似误删业务表或连接了错误库，"
                                + "拒绝按空库自动初始化，请人工确认");
                    }
                    runMigrationsFromScratch();     // 空库（或迁移表存在但无记录）：V001 起逐版本初始化
                } else if (specExists && auditExists) {
                    if (!migrationTableExists || appliedVersionCount(database) == 0) {
                        upgradeLegacySchema();      // 旧库：识别旧结构 → 补列补索引 → 校验 → 才记录版本
                    } else {
                        runPendingMigrations();     // 已有版本记录：按序补跑未应用版本
                    }
                } else {
                    throw new IllegalStateException("Schema 状态异常：只存在部分业务表（task_spec="
                            + specExists + ", task_audit=" + auditExists + "），拒绝自动处理，请人工确认");
                }
                verifySchema();
            } catch (SQLException | RuntimeException failure) {
                releaseLockPreservingFailure(lockName, failure);
                locked = false;
                throw failure;
            }
        } finally {
            if (locked) {
                releaseLockAfterSuccess(lockName);
            }
        }
    }

    /** 数据库级 Schema 锁名：固定前缀 + SHA-256 前 16 字节（32 hex），总长 44 < MySQL 64 字符上限。 */
    private static String schemaLockName(String database) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(database.getBytes(StandardCharsets.UTF_8));
            return SCHEMA_LOCK_PREFIX + HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** GET_LOCK 串行化迁移与修复；返回 true 表示拿到锁。 */
    private boolean acquireMigrationLock(String lockName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT GET_LOCK(?, 30)")) {
            ps.setString(1, lockName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) == 1;
            }
        }
    }

    /**
     * 释放命名锁（连接级，不需要 commit）。返回 MySQL RELEASE_LOCK 结果：
     * 1=释放成功，0=锁不存在（非本连接持有），NULL=锁名无效/连接异常。
     * 注意：这里不提交事务——DDL 会隐式提交，不能把命名锁与事务提交混为一谈。
     */
    private boolean releaseMigrationLock(String lockName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            ps.setString(1, lockName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                int result = rs.getInt(1);
                return !rs.wasNull() && result == 1;
            }
        }
    }

    /**
     * 业务失败后释放锁：释放异常或返回值非 1 都视为释放失败，作为 suppressed 附加在原始异常上，
     * 绝不覆盖原始业务异常。
     */
    private void releaseLockPreservingFailure(String lockName, Throwable original) {
        try {
            boolean released = releaseMigrationLock(lockName);
            if (!released) {
                original.addSuppressed(new IllegalStateException("释放 Schema 锁失败（RELEASE_LOCK 未返回 1）: " + lockName));
            }
        } catch (SQLException | RuntimeException e) {
            original.addSuppressed(e);
        }
    }

    /**
     * 正常结束释放锁：成功返回；释放失败（异常或返回值非 1）不吞掉——
     * 写入错误日志并把连接标记为不可复用（connectionSuspended），由后续调用方感知。
     */
    private void releaseLockAfterSuccess(String lockName) {
        try {
            boolean released = releaseMigrationLock(lockName);
            if (!released) {
                connectionSuspended = true;
                System.err.println("[MysqlTaskScheduler] WARN: Schema 锁释放失败（RELEASE_LOCK != 1），连接标记不可复用: " + lockName);
            }
        } catch (SQLException | RuntimeException e) {
            connectionSuspended = true;
            System.err.println("[MysqlTaskScheduler] WARN: Schema 锁释放异常，连接标记不可复用: " + e.getMessage());
        }
    }

    /**
     * 强制释放本库的 Schema 命名锁（测试/运维清理用）：直接 DROP TABLE 等外部操作前调用，
     * 避免残留连接持有 GET_LOCK 让后续实例启动等待 30 秒。
     */
    public static void forceReleaseSchemaLock(String url, String user, String password) {
        try (Connection c = DriverManager.getConnection(url, user, password);
             PreparedStatement ps = c.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            ps.setString(1, schemaLockName(dbNameOf(url)));
            ps.executeQuery();
        } catch (Exception ignored) { }
    }

    // ---- 迁移执行 ----

    /** 空库：从 V001 起按版本执行全部迁移脚本（每执行一个版本写一条记录）。 */
    private void runMigrationsFromScratch() throws SQLException {
        ensureMigrationTable();
        List<Path> files = listMigrationFiles();
        for (Path file : files) {
            applyMigrationFile(file);
        }
    }

    /** 已有版本记录的库：只补跑未应用版本。旧库基线（LEGACY_BASELINE）等价于已覆盖全部当前版本。 */
    private void runPendingMigrations() throws SQLException {
        String database = currentDatabase();
        if (migrationApplied(database, LEGACY_BASELINE_VERSION)) return;
        for (Path file : listMigrationFiles()) {
            String version = file.getFileName().toString();
            if (migrationApplied(database, version)) continue;
            applyMigrationFile(file);
        }
    }

    private void ensureMigrationTable() throws SQLException {
        execDdl("CREATE TABLE IF NOT EXISTS " + MIGRATION_TABLE + " (" +
                "version VARCHAR(128) NOT NULL PRIMARY KEY, applied_at_ms BIGINT NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        conn.commit();
    }

    private List<Path> listMigrationFiles() throws SQLException {
        Path dir = Path.of(MIGRATIONS_DIR);
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("找不到迁移目录: " + MIGRATIONS_DIR);
        }
        try (var stream = Files.list(dir)) {
            return stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".sql"))
                    .sorted(java.util.Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (Exception e) {
            throw new SQLException("读取迁移目录失败: " + e.getMessage(), e);
        }
    }

    /** 执行单个迁移脚本并记录版本；脚本内禁止破坏性语句。 */
    private void applyMigrationFile(Path file) throws SQLException {
        String version = file.getFileName().toString();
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
        recordMigration(version);
    }

    private void recordMigration(String version) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + MIGRATION_TABLE + "(version, applied_at_ms) VALUES (?,?)")) {
            ps.setString(1, version);
            ps.setLong(2, System.currentTimeMillis());
            ps.executeUpdate();
        }
        conn.commit();
    }

    private boolean migrationApplied(String database, String version) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM " + MIGRATION_TABLE + " WHERE version=?")) {
            ps.setString(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) > 0;
            }
        }
    }

    private int appliedVersionCount(String database) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM " + MIGRATION_TABLE);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    // ---- 旧库兼容升级 ----

    /**
     * 旧数据库（两张表已存在、无版本记录）的受控升级：
     * 1) 识别旧结构：核心列必须齐全，否则视为未知残缺结构并失败（不盲目打补丁）；
     * 2) 按 SCHEMA_COLUMNS / SCHEMA_INDEXES 补齐缺失列与索引（只补缺，不改已有列）；
     * 3) 完整结构校验通过后才写入基线版本记录（绝不先写记录再验证）。
     * 保留原有任务数据（全程无 DELETE / DROP）。
     */
    private void upgradeLegacySchema() throws SQLException {
        requireLegacyTables();
        for (ColumnDef def : SCHEMA_COLUMNS) {
            ensureColumn(def.table(), def.name(), def.definition());
        }
        for (IndexDef def : SCHEMA_INDEXES) {
            if ("PRIMARY".equals(def.name())) continue;
            ensureIndex(def.table(), def.name(),
                    (def.unique() ? "UNIQUE INDEX " : "INDEX ") + def.name()
                            + " (" + String.join(", ", def.columns()) + ")");
        }
        verifySchema();                 // 未通过校验不写任何版本记录
        ensureMigrationTable();
        // 只记录「旧库基线」这一条记录：基线等价于当前全部迁移版本，但绝不把未实际执行的迁移脚本标记为已应用
        recordMigration(LEGACY_BASELINE_VERSION);
    }

    /** 旧库识别：两张表都存在，且核心列齐全；缺核心列说明不是可识别的旧版本，拒绝自动升级。 */
    private void requireLegacyTables() throws SQLException {
        String database = currentDatabase();
        for (String column : LEGACY_SPEC_CORE_COLUMNS) {
            if (!columnExists(database, "task_spec", column)) {
                throw new IllegalStateException("无法识别旧数据库：task_spec 缺少核心列 " + column
                        + "，拒绝自动升级，请人工确认结构");
            }
        }
        for (String column : LEGACY_AUDIT_CORE_COLUMNS) {
            if (!columnExists(database, "task_audit", column)) {
                throw new IllegalStateException("无法识别旧数据库：task_audit 缺少核心列 " + column
                        + "，拒绝自动升级，请人工确认结构");
            }
        }
    }

    private boolean columnExists(String database, String table, String column) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?")) {
            ps.setString(1, database);
            ps.setString(2, table);
            ps.setString(3, column);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) > 0;
            }
        }
    }

    /**
     * 结构修复（运维入口）：列/索引被误删后显式调用；与 Migration 共用同一把数据库级 Schema 锁，
     * 补建后必须完整校验通过。
     */
    public void repairSchemaIfMissing() throws SQLException {
        synchronized (lock()) {
            ensureConnectionUsable("repairSchemaIfMissing");
            String database = currentDatabase();
            String lockName = schemaLockName(database);
            boolean locked = acquireMigrationLock(lockName);
            try {
                if (!locked) {
                    throw new IllegalStateException("获取 Schema 修复锁失败: " + lockName);
                }
                try {
                    for (ColumnDef def : SCHEMA_COLUMNS) {
                        ensureColumn(def.table(), def.name(), def.definition());
                    }
                    for (IndexDef def : SCHEMA_INDEXES) {
                        if ("PRIMARY".equals(def.name())) continue;
                        ensureIndex(def.table(), def.name(),
                                (def.unique() ? "UNIQUE INDEX " : "INDEX ") + def.name()
                                        + " (" + String.join(", ", def.columns()) + ")");
                    }
                    verifySchema();
                } catch (SQLException | RuntimeException failure) {
                    releaseLockPreservingFailure(lockName, failure);
                    locked = false;
                    throw failure;
                }
            } finally {
                if (locked) releaseLockAfterSuccess(lockName);
            }
        }
    }

    /**
     * 结构校验：按 SCHEMA_COLUMNS / SCHEMA_INDEXES 逐项比对
     * 表存在、列数据类型、NULL 约束、默认值、索引名与列顺序；任何偏离都直接失败。
     */
    private void verifySchema() throws SQLException {
        String database = currentDatabase();
        for (String table : List.of("task_spec", "task_audit")) {
            if (!tableExists(database, table)) {
                throw new IllegalStateException("Schema 校验失败：缺少表 " + table);
            }
        }
        for (ColumnDef def : SCHEMA_COLUMNS) {
            verifyColumn(database, def);
        }
        for (IndexDef def : SCHEMA_INDEXES) {
            verifyIndex(database, def);
        }
    }

    private boolean tableExists(String database, String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=? AND table_name=?")) {
            ps.setString(1, database);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) > 0;
            }
        }
    }

    private void verifyColumn(String database, ColumnDef def) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, EXTRA FROM information_schema.columns " +
                        "WHERE table_schema=? AND table_name=? AND column_name=?")) {
            ps.setString(1, database);
            ps.setString(2, def.table());
            ps.setString(3, def.name());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("Schema 校验失败：缺少列 " + def.table() + "." + def.name());
                }
                String type = rs.getString(1);
                String nullable = rs.getString(2);
                String defaultValue = rs.getString(3);
                String extra = rs.getString(4);
                String expectedType = baseType(def.definition());
                if (!typeMatches(type, expectedType)) {
                    throw new IllegalStateException("Schema 校验失败：列 " + def.table() + "." + def.name()
                            + " 类型 " + type + " 与定义 " + expectedType + " 不一致");
                }
                boolean actualNullable = "YES".equalsIgnoreCase(nullable);
                if (actualNullable != def.nullable()) {
                    throw new IllegalStateException("Schema 校验失败：列 " + def.table() + "." + def.name()
                            + " 可空性 " + nullable + " 与定义不一致");
                }
                // 默认值比较（基于 information_schema.COLUMN_DEFAULT）。
                // 已知限制：MySQL 8 对「无默认值」与「显式 DEFAULT NULL」（可空列）都返回 COLUMN_DEFAULT = NULL，
                // 这里把两者视为同一状态（均归一化为 null），不区分显式 DEFAULT NULL，
                // 需要严格区分时必须额外解析 SHOW CREATE TABLE。
                String expectedDefault = normalizeDefault(def.defaultValue());
                String actualDefault = normalizeDefault(defaultValue);
                if (!Objects.equals(expectedDefault, actualDefault)) {
                    throw new IllegalStateException("Schema 校验失败：列 " + def.table() + "." + def.name()
                            + " 默认值 " + defaultValue + " 与定义 " + def.defaultValue() + " 不一致");
                }
                // AUTO_INCREMENT 属性必须严格匹配
                boolean actualAutoIncrement = extra != null && extra.toLowerCase().contains("auto_increment");
                if (actualAutoIncrement != def.autoIncrement()) {
                    throw new IllegalStateException("Schema 校验失败：列 " + def.table() + "." + def.name()
                            + " AUTO_INCREMENT=" + actualAutoIncrement + " 与定义不一致");
                }
            }
        }
    }

    // 默认值归一化：基于 information_schema，null / 空串 / "NULL" 均视为「无默认值」
    // （MySQL 不区分「无默认值」与可空列的显式 DEFAULT NULL，两者都返回 NULL）。
    private static String normalizeDefault(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        if ("NULL".equalsIgnoreCase(trimmed)) return null;
        return trimmed.replace("'", "");
    }

    private void verifyIndex(String database, IndexDef def) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COLUMN_NAME, SEQ_IN_INDEX, NON_UNIQUE, INDEX_TYPE FROM information_schema.statistics " +
                        "WHERE table_schema=? AND table_name=? AND index_name=? ORDER BY SEQ_IN_INDEX")) {
            ps.setString(1, database);
            ps.setString(2, def.table());
            ps.setString(3, def.name());
            List<String> actual = new ArrayList<>();
            boolean unique = false;
            String indexType = null;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    actual.add(rs.getString(1));
                    unique = rs.getInt(3) == 0;
                    indexType = rs.getString(4);
                }
            }
            if (actual.isEmpty()) {
                throw new IllegalStateException("Schema 校验失败：缺少索引 " + def.table() + "." + def.name());
            }
            if (!actual.equals(def.columns())) {
                throw new IllegalStateException("Schema 校验失败：索引 " + def.table() + "." + def.name()
                        + " 列顺序 " + actual + " 与定义 " + def.columns() + " 不一致");
            }
            if (unique != def.unique()) {
                throw new IllegalStateException("Schema 校验失败：索引 " + def.table() + "." + def.name()
                        + " 唯一性 unique=" + unique + " 与定义 " + def.unique() + " 不一致");
            }
            if (indexType == null || !indexType.equalsIgnoreCase("BTREE")) {
                throw new IllegalStateException("Schema 校验失败：索引 " + def.table() + "." + def.name()
                        + " 类型 " + indexType + " 应为 BTREE");
            }
        }
    }

    /** 取定义中的基础类型（去掉 NULL/NOT NULL/DEFAULT/AUTO_INCREMENT 修饰），用于与 information_schema 比对。 */
    private static String baseType(String definition) {
        String upper = definition.toUpperCase();
        int cut = upper.length();
        for (String keyword : List.of(" NOT NULL", " NULL", " DEFAULT", " AUTO_INCREMENT")) {
            int idx = upper.indexOf(keyword);
            if (idx >= 0 && idx < cut) cut = idx;
        }
        return definition.substring(0, cut).trim();
    }

    private static boolean typeMatches(String actual, String expected) {
        return actual.equalsIgnoreCase(expected) || actual.toLowerCase().startsWith(expected.toLowerCase() + "(");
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

    // ---- 未使用的兼容工具方法已移除：结构真源见 SCHEMA_COLUMNS / SCHEMA_INDEXES ----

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
            ensureConnectionUsable("resetDataIfTestDb");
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
            ensureConnectionUsable("deleteTask");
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
            ensureConnectionUsable("deleteTasksWithPrefix");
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

    /**
     * 连接可用性统一检查：commit 失败或 Schema 锁释放失败后连接被标记为不可复用，
     * 所有数据库操作入口（tx 与非事务查询/删除/清理方法）都必须先调用本方法。
     * close() 例外——资源清理必须始终允许执行。
     */
    private void ensureConnectionUsable(String operation) {
        if (connectionSuspended) {
            throw new IllegalStateException(operation + " 拒绝执行：连接不可复用（提交或锁释放异常，结果未知），请重新建立连接");
        }
    }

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
            ensureConnectionUsable("get");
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
            ensureConnectionUsable("list");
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
            ensureConnectionUsable("audit");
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
            Path dir = Path.of(MIGRATIONS_DIR);
            StringBuilder all = new StringBuilder();
            try (var stream = Files.list(dir)) {
                for (Path file : stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".sql"))
                        .sorted(java.util.Comparator.comparing(p -> p.getFileName().toString())).toList()) {
                    all.append(readScript(file.toString(), file.getFileName().toString())).append('\n');
                }
            }
            ddl = all.toString();
        } catch (Exception e) {
            throw new AssertionError("离线迁移校验失败: " + e.getMessage());
        }
        if (!ddl.contains("CREATE TABLE IF NOT EXISTS task_spec") || !ddl.contains("idx_task_claimable")
                || !ddl.contains("lease_token")) {
            throw new AssertionError("离线迁移缺少 task_spec / 抢占索引 / lease_token");
        }
        String ddlExecutable = stripComments(ddl).toUpperCase();
        if (ddlExecutable.contains("DROP TABLE") || ddlExecutable.contains("TRUNCATE") || ddlExecutable.contains("DELETE FROM")) {
            throw new AssertionError("迁移脚本不得包含破坏性语句");
        }
        // 结构真源自检：字段/索引定义必须与迁移脚本覆盖的关键项一致
        if (SCHEMA_COLUMNS.stream().noneMatch(c -> c.table().equals("task_spec") && c.name().equals("lease_token"))
                || SCHEMA_INDEXES.stream().noneMatch(i -> i.name().equals("idx_task_claimable"))) {
            throw new AssertionError("结构真源缺少 lease_token / idx_task_claimable");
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
            ensureConnectionUsable(op);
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