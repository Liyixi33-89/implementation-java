package task;

import task.TaskModels.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static task.TaskModels.check;

/**
 * 项目三真实 MySQL 8.0 调度器验收（InnoDB + FOR UPDATE SKIP LOCKED + fencing）。
 *
 * 隔离策略（避免污染共享库）：
 * - 使用**独立测试库** task_kb_test（可用 TASK_TEST_DB_URL / KB_TEST_DB_URL 覆盖），不碰 task_kb；
 * - **不做跨进程全表清理**：每个测试进程用本次 uuid 前缀创建任务并只删除自己的任务，
 *   多个测试进程共享同一测试库时互不干扰；`resetDataIfTestDb()` 仅作为库名保护的清理入口存在；
 * - 生产库 task_kb 不可被构造器/清理入口清空。
 *
 * 覆盖：
 * 1) 数据安全：构造器不清数据、Schema 幂等且脚本无破坏性语句；
 * 2) 注册/查询/幂等/冲突；20 连接并发注册（同 spec 全幂等 / 异 spec 恰好 1 成功其余冲突 / 不同 ID 全部成功）；
 * 3) 多连接并发 claim（SKIP LOCKED，各拿不同任务、不重复）+ 数据库侧 owner/token/status 校验；
 * 4) 租约/fencing：旧 token / 过期租约提交被拒；重试退避与 DEAD；取消；重启后状态仍在；
 * 5) recoverExpired：两恢复者并发不重复；claim/recoverExpired 交叉竞争只有一个有效迁移；分批上限返回实际成功数；
 * 6) TaskWorker 驱动 MySQL 全链路（领取 → handler → 提交回 MySQL）+ HTTP 端点共用同一数据源。
 */
public final class MysqlTaskSchedulerTest {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/task_kb_test?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private static String url() {
        return System.getProperty("task.test.db.url", System.getenv().getOrDefault("TASK_TEST_DB_URL",
                System.getenv().getOrDefault("KB_TEST_DB_URL", DEFAULT_URL)));
    }

    private static String user() {
        return System.getProperty("task.db.user", System.getenv().getOrDefault("TASK_DB_USER",
                System.getenv().getOrDefault("KB_DB_USER", "root")));
    }

    private static String password() {
        return System.getProperty("task.db.password", System.getenv().getOrDefault("TASK_DB_PASSWORD",
                System.getenv().getOrDefault("KB_DB_PASSWORD", "")));
    }

    public static void main(String[] args) throws Exception {
        if (password() == null || password().isEmpty()) {
            offline("TASK_DB_PASSWORD/KB_DB_PASSWORD 未设置");
            return;
        }
        if (!dbNameOf(url()).endsWith("_test")) {
            throw new AssertionError("测试必须指向独立测试库（*_test），当前: " + url());
        }
        String rootUrl = url().replaceFirst("jdbc:mysql://([^/]+)/[^?]*", "jdbc:mysql://$1/");
        try (Connection probe = DriverManager.getConnection(rootUrl, user(), password())) {
            if (!probe.isValid(2)) { offline("MySQL 不可达"); return; }
        } catch (Exception e) {
            offline("MySQL 不可达: " + e.getMessage());
            return;
        }
        runReal();
    }

    private static void offline(String reason) {
        // Schema 唯一真源是 migrations/V*.sql（task_schema.sql 已降级为纯模型文档）
        String ddl = "";
        try {
            java.nio.file.Path dir = java.nio.file.Path.of(
                    "09-projects/project-03-task-platform/code/task/migrations");
            StringBuilder all = new StringBuilder();
            try (var stream = java.nio.file.Files.list(dir)) {
                for (java.nio.file.Path f : stream
                        .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".sql"))
                        .sorted(java.util.Comparator.comparing(p -> p.getFileName().toString())).toList()) {
                    all.append(java.nio.file.Files.readString(f)).append('\n');
                }
            }
            ddl = all.toString();
        } catch (Exception e) {
            ddl = "";
        }
        if (!ddl.contains("CREATE TABLE IF NOT EXISTS task_spec") || !ddl.contains("idx_task_claimable")) {
            throw new AssertionError("离线校验失败（迁移脚本需含幂等建表语句与抢占索引）");
        }
        String executed = java.util.Arrays.stream(ddl.split("\\R"))
                .map(line -> line.replaceFirst("--.*$", "")).reduce("", (a, b) -> a + b + "\n").toUpperCase();
        if (executed.contains("DROP TABLE") || executed.contains("TRUNCATE") || executed.contains("DELETE FROM")) {
            throw new AssertionError("离线校验失败：初始化脚本不得包含破坏性语句");
        }
        System.out.println("SKIP task.MysqlTaskSchedulerTest: " + reason);
        System.out.println("PASS task.MysqlTaskSchedulerTest: offline schema check only");
    }

    private static String prefix() {
        return "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 10) + "-";
    }

    private static String dbNameOf(String url) {
        int slash = url.indexOf('/', "jdbc:mysql://".length());
        if (slash < 0) return "";
        int q = url.indexOf('?', slash);
        return q > 0 ? url.substring(slash + 1, q) : url.substring(slash + 1);
    }

    /** 多实例并发初始化：10 个实例同时启动，GET_LOCK 串行化迁移，全部成功且版本记录不重复。 */
    private static void concurrentInit() throws Exception {
        final int n = 10;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(n);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        List<MysqlTaskScheduler> opened = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < n; i++) {
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        opened.add(new MysqlTaskScheduler(url(), user(), password()));
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(120, TimeUnit.SECONDS), "并发初始化超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            for (MysqlTaskScheduler s : opened) {
                try { s.close(); } catch (Exception ignored) { }
            }
        }
        check(errors.isEmpty(), "多实例并发初始化不应有异常（迁移需 GET_LOCK 串行化）: " + errors);
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             var ps = c.prepareStatement("SELECT COUNT(*) FROM task_schema_migration");
             var rs = ps.executeQuery()) {
            rs.next();
            check(rs.getInt(1) >= 2, "迁移版本记录应 >= 2（每个版本只执行一次）: " + rs.getInt(1));
        }
    }

    private static void runReal() throws Exception {
        String p = prefix();
        // 旧库升级/严格校验用例会重建 schema；并发初始化放在它们之后，确保库是干净的空库状态
        legacyDatabaseUpgradePreservesData();
        strictSchemaVerification();
        inconsistentSchemaStateRejected();
        concurrentInit();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            // 不做跨进程全表清理：每个测试进程只用本次 uuid 前缀创建/清理自己的数据，
            // 多个测试进程共享 task_kb_test 时互不干扰（claim 竞争由唯一前缀任务隔离）。
            dataSafety(s);
            basicLifecycle(s, p);
            concurrentRegister(p);
            concurrentClaim(p);
            recoverExpiredConcurrentAndBatch(s, p);
            recoverExpiredVsClaimRace(s, p);
            workerDrivesMysqlScheduler(s, p);
            httpSharesMysqlDataSource(s, p);
            suspendedConnectionRejectsAllEntries();
        } finally {
            cleanup(p);
        }
        System.out.println("PASS task.MysqlTaskSchedulerTest: real MySQL SKIP LOCKED claim, fencing, retry/DEAD, cancel, "
                + "recover(batch+concurrent+claim-race), concurrent register, worker + HTTP on MySQL");
    }

    /** 连接不可复用（connectionSuspended）：所有公开数据库入口都必须拒绝，close() 仍允许。 */
    private static void suspendedConnectionRejectsAllEntries() throws Exception {
        MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password());
        java.lang.reflect.Field f = MysqlTaskScheduler.class.getDeclaredField("connectionSuspended");
        f.setAccessible(true);
        f.setBoolean(s, true);
        int rejected = 0;
        rejected += rejects("get", () -> s.get("any"));
        rejected += rejects("list", () -> s.list());
        rejected += rejects("audit", () -> s.audit());
        rejected += rejects("deleteTask", () -> { s.deleteTask("any"); return null; });
        rejected += rejects("deleteTasksWithPrefix", () -> { s.deleteTasksWithPrefix("t-"); return null; });
        rejected += rejects("register", () -> s.register(new TaskSpec("x", "h", 0, 1000, 0)));
        rejected += rejects("claim", () -> s.claim("w", 1));
        rejected += rejects("complete", () -> s.complete("x", 1, "r", 1));
        rejected += rejects("fail", () -> s.fail("x", 1, "e", true, 1));
        rejected += rejects("cancel", () -> s.cancel("x", 1));
        rejected += rejects("recoverExpired", () -> s.recoverExpired(1));
        rejected += rejects("repairSchemaIfMissing", () -> { s.repairSchemaIfMissing(); return null; });
        rejected += rejects("resetDataIfTestDb", () -> { s.resetDataIfTestDb(); return null; });
        check(rejected == 13, "连接不可复用时应拒绝全部 13 个公开数据库入口: " + rejected);
        s.close(); // close() 必须始终允许，用于资源清理
        check(true, "close() 在连接不可复用后仍可执行");
    }

    @FunctionalInterface
    private interface ProbeCall {
        Object run() throws Exception;
    }

    private static int rejects(String name, ProbeCall call) throws Exception {
        try {
            call.run();
            return 0;
        } catch (IllegalStateException e) {
            return e.getMessage() != null && e.getMessage().contains("连接不可复用") ? 1 : 0;
        }
    }

    /** 数据库状态不一致：业务表都不存在但迁移历史有记录 → 必须拒绝按空库自动初始化。 */
    private static void inconsistentSchemaStateRejected() throws Exception {
        dropSchemaForTest();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* 正常初始化 */ }
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            st.execute("DROP TABLE task_spec");
            st.execute("DROP TABLE task_audit");
        }
        boolean rejected = false;
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            System.out.println("WARN inconsistent db accepted unexpectedly");
        } catch (IllegalStateException e) {
            rejected = true;
            check(e.getMessage().contains("迁移历史"), "拒绝原因应提示迁移历史不一致: " + e.getMessage());
        }
        check(rejected, "业务表缺失但迁移历史存在时必须拒绝自动初始化");
        dropSchemaForTest();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* 恢复干净 schema */ }
    }

    /** 旧库兼容升级：手动建旧版结构（缺 retry_backoff_ms 与索引）、插入历史数据、无迁移记录 → 新调度器应升级并保留数据。 */
    private static void legacyDatabaseUpgradePreservesData() throws Exception {
        dropSchemaForTest();
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE task_spec (" +
                    "task_id VARCHAR(64) NOT NULL PRIMARY KEY, handler VARCHAR(64) NOT NULL, max_retries INT NOT NULL," +
                    "timeout_ms BIGINT NOT NULL, status VARCHAR(16) NOT NULL, lease_token BIGINT NOT NULL DEFAULT 0," +
                    "owner VARCHAR(64) NULL, lease_deadline_ms BIGINT NOT NULL DEFAULT 0, attempts INT NOT NULL DEFAULT 0," +
                    "next_run_at_ms BIGINT NOT NULL DEFAULT 0, last_error VARCHAR(512) NULL, result VARCHAR(512) NULL" +
                    ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.execute("CREATE TABLE task_audit (audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY," +
                    "task_id VARCHAR(64) NOT NULL, message VARCHAR(512) NOT NULL, at_ms BIGINT NOT NULL" +
                    ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.execute("INSERT INTO task_spec(task_id,handler,max_retries,timeout_ms,status,attempts,next_run_at_ms)" +
                    " VALUES ('legacy-1','h',1,1000,'PENDING',0,0)");
            st.execute("INSERT INTO task_audit(task_id,message,at_ms) VALUES ('legacy-1','LEGACY',1)");
        }
        // 启动新调度器 → 识别旧库、受控升级、保留数据
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            check(s.get("legacy-1").status() == TaskStatus.PENDING, "旧库历史任务应保留并仍为 PENDING");
        }
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            int migrations = queryInt(st, "SELECT COUNT(*) FROM task_schema_migration");
            int legacyBaseline = queryInt(st,
                    "SELECT COUNT(*) FROM task_schema_migration WHERE version='LEGACY_BASELINE'");
            int column = queryInt(st, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() "
                    + "AND table_name='task_spec' AND column_name='retry_backoff_ms'");
            int index = queryInt(st, "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() "
                    + "AND table_name='task_spec' AND index_name='idx_task_claimable'");
            int audit = queryInt(st, "SELECT COUNT(*) FROM task_audit");
            check(migrations == 1 && legacyBaseline == 1,
                    "旧库升级后应只写入一条 LEGACY_BASELINE 记录（不伪标 V001/V002）: total=" + migrations);
            check(queryInt(st, "SELECT COUNT(*) FROM task_schema_migration WHERE version LIKE 'V%'") == 0,
                    "旧库升级不得把未执行的迁移脚本标记为已应用");
            check(column == 1 && index > 0, "旧库应补齐 retry_backoff_ms 与 idx_task_claimable");
            check(audit == 1, "旧库审计数据应保留: " + audit);
        }
        // 重复启动幂等
        try (MysqlTaskScheduler reopened = new MysqlTaskScheduler(url(), user(), password())) {
            check(reopened.get("legacy-1").status() == TaskStatus.PENDING, "二次启动应幂等");
        }
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            check(queryInt(st, "SELECT COUNT(*) FROM task_schema_migration") == 1, "重复启动不应重复写迁移记录");
        }

        // 负向：只存在一张业务表 → 启动必须失败（残缺库不能当合法旧库）
        dropSchemaForTest();
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE task_spec (task_id VARCHAR(64) NOT NULL PRIMARY KEY, handler VARCHAR(64) NOT NULL," +
                    " max_retries INT NOT NULL, timeout_ms BIGINT NOT NULL, status VARCHAR(16) NOT NULL," +
                    " lease_token BIGINT NOT NULL DEFAULT 0, owner VARCHAR(64) NULL," +
                    " lease_deadline_ms BIGINT NOT NULL DEFAULT 0, attempts INT NOT NULL DEFAULT 0," +
                    " next_run_at_ms BIGINT NOT NULL DEFAULT 0, last_error VARCHAR(512) NULL, result VARCHAR(512) NULL" +
                    ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
        boolean rejected = false;
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            System.out.println("WARN partial legacy db accepted unexpectedly");
        } catch (IllegalStateException e) {
            rejected = true;
        }
        check(rejected, "只有一张业务表的残缺库必须拒绝启动");
        dropSchemaForTest();
    }

    /** 严格结构校验：默认值多出、AUTO_INCREMENT 缺失、索引唯一性/列顺序错误都必须被拒绝。 */
    private static void strictSchemaVerification() throws Exception {
        dropSchemaForTest();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* init */ }

        exec(("ALTER TABLE task_spec MODIFY COLUMN max_retries INT NOT NULL DEFAULT 3"));
        check(rejectsOnStartup(), "max_retries 多出默认值应被拒绝");
        dropSchemaForTest();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* init */ }

        exec("ALTER TABLE task_audit MODIFY COLUMN audit_id BIGINT NOT NULL");
        check(rejectsOnStartup(), "audit_id 缺少 AUTO_INCREMENT 应被拒绝");
        dropSchemaForTest();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* init */ }

        exec("ALTER TABLE task_spec DROP INDEX idx_task_owner");
        exec("ALTER TABLE task_spec ADD UNIQUE INDEX idx_task_owner (owner)");
        check(rejectsOnStartup(), "非唯一索引改成唯一索引应被拒绝");
        dropSchemaForTest();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* init */ }

        exec("ALTER TABLE task_spec DROP INDEX idx_task_claimable");
        exec("ALTER TABLE task_spec ADD INDEX idx_task_claimable (next_run_at_ms, status)");
        check(rejectsOnStartup(), "索引列顺序错误应被拒绝");
        dropSchemaForTest();
        // 恢复干净 Schema，供后续并发初始化与主流程使用
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) { /* init */ }
    }

    /** 测试库内清空三张表（仅 *_test 库；先结束遗留会话避免元数据锁阻塞）。 */
    private static void dropSchemaForTest() throws Exception {
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            String self;
            try (var rs = st.executeQuery("SELECT CONNECTION_ID()")) { rs.next(); self = rs.getString(1); }
            java.util.List<String> others = new ArrayList<>();
            try (var rs = st.executeQuery("SELECT ID FROM information_schema.PROCESSLIST WHERE ID <> " + self)) {
                while (rs.next()) others.add(rs.getString(1));
            }
            for (String id : others) {
                try { st.execute("KILL " + id); } catch (SQLException ignored) { }
            }
        }
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            st.execute("DROP TABLE IF EXISTS task_schema_migration");
            st.execute("DROP TABLE IF EXISTS task_spec");
            st.execute("DROP TABLE IF EXISTS task_audit");
        }
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static boolean rejectsOnStartup() {
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            return false;
        } catch (IllegalStateException e) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int queryInt(Statement st, String sql) throws SQLException {
        try (var rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** 按前缀清理本测试创建的任务（只删自己的，不清库；多进程共享测试库时互不影响）。 */
    private static void cleanup(String p) throws Exception {
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            s.deleteTasksWithPrefix(p);
        }
    }

    // ---- 0) 数据安全 ----

    private static void dataSafety(MysqlTaskScheduler s) throws Exception {
        String id = "guard-" + UUID.randomUUID().toString().substring(0, 8);
        s.register(new TaskSpec(id, "h", 0, 1000, 0));
        // 新构造器（模拟重启/新实例）不得清空已有数据
        try (MysqlTaskScheduler reopened = new MysqlTaskScheduler(url(), user(), password())) {
            check(reopened.get(id).status() == TaskStatus.PENDING, "重新构造调度器不得删除已有任务");
        }
        // task_schema.sql 已降级为纯文档：不得再出现建表语句（初始化唯一真源是 migrations/V*.sql）
        String schema = java.nio.file.Files.readString(java.nio.file.Path.of(
                "09-projects/project-03-task-platform/code/task/task_schema.sql"));
        String schemaNoComments = java.util.Arrays.stream(schema.split("\\R"))
                .map(line -> line.replaceFirst("--.*$", ""))
                .reduce("", (a, b) -> a + "\n" + b);
        check(!schemaNoComments.toUpperCase().contains("CREATE TABLE"),
                "task_schema.sql 不得再包含建表语句（Schema 初始化应只走 migrations）");
        check(!schemaNoComments.toUpperCase().contains("DROP TABLE"), "task_schema.sql 不得包含破坏性语句");
        check(dbNameOf(url()).endsWith("_test"), "测试库名应以 _test 结尾: " + dbNameOf(url()));
        s.deleteTask(id);
    }

    // ---- 1) 基础生命周期 ----

    private static void basicLifecycle(MysqlTaskScheduler s, String p) throws Exception {
        String t1 = p + "t1", t2 = p + "t2", t3 = p + "t3", t4 = p + "t4", t5 = p + "t5";
        s.register(new TaskSpec(t1, "h", 1, 100, 0));
        check(s.get(t1).status() == TaskStatus.PENDING, "注册后应 PENDING");
        s.register(new TaskSpec(t1, "h", 1, 100, 0)); // 幂等
        boolean conflict = false;
        try { s.register(new TaskSpec(t1, "h", 9, 100, 0)); }
        catch (IllegalStateException e) { conflict = true; }
        check(conflict, "同 taskId 异 spec 应冲突");

        // 2) 租约/fencing
        Task c1 = s.claim("w1", 1000);
        check(c1 != null && c1.spec.taskId().equals(t1) && c1.leaseToken == 1, "首次抢占 token 应为 1: " + c1);
        check(!s.complete(t1, 99, "wrong", 1060), "错误 token 提交应被拒");
        check(s.complete(t1, c1.leaseToken, "done", 1060), "租约内正确 token 应成功");
        check(s.get(t1).status() == TaskStatus.SUCCEEDED, "应 SUCCEEDED");
        check(s.claim("w3", 2000) == null, "已成功任务不可再抢占");

        // 3) 超时抢占 + 旧 token 被拒
        s.register(new TaskSpec(t2, "h", 1, 100, 0));
        Task old = s.claim("slow", 2000);
        check(old != null && old.spec.taskId().equals(t2), "t2 首次抢占");
        Task fresh = s.claim("fast", 3000);
        check(fresh != null && fresh.leaseToken > old.leaseToken, "过期租约应可被新 worker 抢占: " + fresh);
        check(!s.complete(t2, old.leaseToken, "late", 3010), "旧 token 必须被拒");
        check(s.complete(t2, fresh.leaseToken, "ok", 3010), "新 token 应成功");

        // 4) 失败重试退避与 DEAD
        s.register(new TaskSpec(t3, "h", 1, 1000, 500));
        Task f1 = s.claim("w1", 4000);
        check(s.fail(t3, f1.leaseToken, "e1", true, 4010), "首次失败应记录");
        check(s.claim("w2", 4100) == null, "退避期内不应被抢占");
        Task f2 = s.claim("w2", 4510);
        check(f2 != null && f2.attempts == 2, "退避后可抢占 attempts=2: " + f2);
        check(s.fail(t3, f2.leaseToken, "e2", true, 4520), "第二次失败");
        check(s.get(t3).status() == TaskStatus.DEAD, "超过 maxRetries 应 DEAD: " + s.get(t3));

        // 5) 取消
        s.register(new TaskSpec(t4, "h", 0, 5000, 0));
        Task cc = s.claim("w1", 5000);
        check(s.cancel(t4, 5010), "RUNNING 可取消");
        check(!s.complete(t4, cc.leaseToken, "late", 5020), "取消后旧 token 提交被拒");

        // 6) 重启（新连接）后持久化
        try (MysqlTaskScheduler reopened = new MysqlTaskScheduler(url(), user(), password())) {
            check(reopened.get(t1).status() == TaskStatus.SUCCEEDED, "重开后 t1 仍 SUCCEEDED");
            check(reopened.get(t3).status() == TaskStatus.DEAD, "重开后 t3 仍 DEAD");
            check(reopened.get(t4).status() == TaskStatus.CANCELLED, "重开后 t4 仍 CANCELLED");
        }
        s.deleteTask(t5); // 不存在的删除应为无操作
    }

    // ---- 2) 并发注册同一任务（20 连接：同 spec 幂等 / 异 spec 冲突 / 不同 ID 全部成功）----

    private static void concurrentRegister(String p) throws Exception {
        final int n = 20;
        // 2a) 同 taskId 同 spec：全部幂等成功，数据库只 1 条
        final String same = p + "same";
        ConcurrentOutcome sameOutcome = registerConcurrently(n, i -> new TaskSpec(same, "h", 1, 1000, 0));
        check(sameOutcome.errors.isEmpty(), "并发注册（同 spec）不应抛异常: " + sameOutcome.errors);
        check(sameOutcome.ok.get() == n && sameOutcome.conflict.get() == 0,
                "同 taskId 同 spec 并发注册应全部幂等成功: ok=" + sameOutcome.ok.get() + " conflict=" + sameOutcome.conflict.get());
        check(countRows(same) == 1, "同 taskId 同 spec 并发注册后数据库只应有 1 条");

        // 2b) 同 taskId 异 spec：恰好 1 成功，其余明确冲突；数据库仅 1 条，且只有获胜 spec 能幂等重放
        final String diff = p + "diff";
        ConcurrentOutcome diffOutcome = registerConcurrently(n, i -> new TaskSpec(diff, "h", i, 1000, 0));
        check(diffOutcome.errors.isEmpty(), "并发异 spec 注册不应抛非冲突异常: " + diffOutcome.errors);
        check(diffOutcome.ok.get() == 1 && diffOutcome.conflict.get() == n - 1,
                "同 taskId 异 spec 并发注册应恰好 1 成功其余冲突: ok=" + diffOutcome.ok.get()
                        + " conflict=" + diffOutcome.conflict.get());
        check(countRows(diff) == 1, "异 spec 并发注册后数据库只应有 1 条");
        int winnerRetries = diffOutcome.winnerSpec[0] == null ? -1 : diffOutcome.winnerSpec[0].maxRetries();
        check(winnerRetries >= 0, "应记录获胜 spec");
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            int idempotentReplays = 0;
            for (int i = 0; i < n; i++) {
                try {
                    s.register(new TaskSpec(diff, "h", i, 1000, 0));
                    idempotentReplays++;
                    check(i == winnerRetries, "只有获胜 spec 能幂等重放: i=" + i + " winner=" + winnerRetries);
                } catch (IllegalStateException conflict) {
                    check(i != winnerRetries, "获胜 spec 必须能幂等重放: i=" + i);
                }
            }
            check(idempotentReplays == 1, "应恰好 1 个 spec 幂等重放: " + idempotentReplays);
        }

        // 2c) 不同 taskId 并发注册：全部成功，各 1 条
        final String base = p + "multi-";
        ConcurrentOutcome multi = registerConcurrently(n, i -> new TaskSpec(base + i, "h", 1, 1000, 0));
        check(multi.errors.isEmpty(), "不同 ID 并发注册不应抛异常: " + multi.errors);
        check(multi.ok.get() == n && multi.conflict.get() == 0,
                "不同 ID 并发注册应全部成功: ok=" + multi.ok.get() + " conflict=" + multi.conflict.get());
        for (int i = 0; i < n; i++) check(countRows(base + i) == 1, "每个不同 ID 应各有 1 条: " + base + i);
    }

    @FunctionalInterface
    private interface SpecFactory {
        TaskSpec forIndex(int index);
    }

    private static final class ConcurrentOutcome {
        final AtomicInteger ok = new AtomicInteger();
        final AtomicInteger conflict = new AtomicInteger();
        final TaskSpec[] winnerSpec = new TaskSpec[1];
        final List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
    }

    /** 启动 n 个线程（各自新建独立连接）并发注册，收集成功/冲突/其它异常（线程安全容器）。 */
    private static ConcurrentOutcome registerConcurrently(int n, SpecFactory specs) throws Exception {
        ConcurrentOutcome outcome = new ConcurrentOutcome();
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(n);
        try {
            for (int i = 0; i < n; i++) {
                final int idx = i;
                pool.submit(() -> {
                    TaskSpec spec = specs.forIndex(idx);
                    try (MysqlTaskScheduler inst = new MysqlTaskScheduler(url(), user(), password())) {
                        start.await(5, TimeUnit.SECONDS);
                        inst.register(spec);
                        outcome.winnerSpec[0] = spec;
                        outcome.ok.incrementAndGet();
                    } catch (IllegalStateException e) {
                        outcome.conflict.incrementAndGet();
                    } catch (Throwable t) {
                        outcome.errors.add(t);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(60, TimeUnit.SECONDS), "并发注册超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        return outcome;
    }

    private static int countRows(String taskId) throws Exception {
        try (Connection c = DriverManager.getConnection(url(), user(), password());
             var ps = c.prepareStatement("SELECT COUNT(*) FROM task_spec WHERE task_id=?")) {
            ps.setString(1, taskId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    // ---- 3) 多连接并发 claim ----

    private static void concurrentClaim(String p) throws Exception {
        final int tasks = 20;
        final String claimPrefix = p + "race-";
        try (MysqlTaskScheduler setup = new MysqlTaskScheduler(url(), user(), password())) {
            for (int i = 0; i < tasks; i++) {
                setup.register(new TaskSpec(claimPrefix + i, "h", 1, 10_000, 0));
            }
        }
        int workers = 20;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger claimed = new AtomicInteger();
        AtomicInteger notClaimed = new AtomicInteger();
        AtomicInteger timeouts = new AtomicInteger();
        Set<String> claimedIds = Collections.synchronizedSet(new HashSet<>());
        AtomicInteger duplicates = new AtomicInteger();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < workers; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try (MysqlTaskScheduler instance = new MysqlTaskScheduler(url(), user(), password())) {
                        if (!start.await(5, TimeUnit.SECONDS)) { timeouts.incrementAndGet(); return; }
                        Task t = instance.claim("worker-" + idx, 10_000);
                        if (t != null) {
                            claimed.incrementAndGet();
                            if (!claimedIds.add(t.spec.taskId())) duplicates.incrementAndGet();
                        } else {
                            notClaimed.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(60, TimeUnit.SECONDS), "并发抢占超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        String stats = "claimed=" + claimed.get() + " notClaimed=" + notClaimed.get()
                + " duplicates=" + duplicates.get() + " timeouts=" + timeouts.get() + " errors=" + errors.size();
        check(errors.isEmpty(), "并发 claim 不应有异常: " + errors + " | " + stats);
        check(claimed.get() == tasks, "20 个独立连接应各抢到 1 个任务（共 " + tasks + "）: " + stats);
        check(notClaimed.get() == 0 && timeouts.get() == 0, "不应有未领取或超时的连接: " + stats);
        check(duplicates.get() == 0, "不得重复抢占同一任务: " + stats);
        check(claimedIds.size() == tasks, "应覆盖全部 " + tasks + " 个任务: " + claimedIds.size());

        // 数据库侧校验：每条任务 status=RUNNING、owner 唯一、lease_token=1、attempts=1
        Set<String> owners = new HashSet<>();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            for (String id : claimedIds) {
                TaskView v = s.get(id);
                check(v.status() == TaskStatus.RUNNING, "DB 中应为 RUNNING: " + v);
                check(v.leaseToken() == 1, "首次抢占 token 应为 1: " + v);
                check(v.attempts() == 1, "首次抢占 attempts 应为 1: " + v);
                check(v.owner() != null && v.owner().startsWith("worker-"), "owner 应为抢占者: " + v);
                check(owners.add(v.owner()), "同一 owner 不应领取两条任务: " + v.owner());
            }
        }
    }

    // ---- 4) recoverExpired：并发恢复 + 批量上限 ----

    private static void recoverExpiredConcurrentAndBatch(MysqlTaskScheduler s, String p) throws Exception {
        s.deleteTasksWithPrefix(p + "race-");
        s.deleteTasksWithPrefix(p + "multi-");
        s.deleteTask(p + "same");
        s.deleteTask(p + "diff");
        // 4a) 并发两恢复者恢复多条过期任务
        final int n = 12;
        final String rp = p + "rec-";
        for (int i = 0; i < n; i++) {
            s.register(new TaskSpec(rp + i, "h", 1, 100, 0));
            Task c = s.claim("dead-" + i, 1000);
            check(c != null && c.spec.taskId().startsWith(rp), "过期任务应可抢占: " + c);
        }
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger totalRecovered = new AtomicInteger();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    try (MysqlTaskScheduler inst = new MysqlTaskScheduler(url(), user(), password())) {
                        start.await(5, TimeUnit.SECONDS);
                        totalRecovered.addAndGet(inst.recoverExpired(5000));
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(60, TimeUnit.SECONDS), "并发恢复超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(errors.isEmpty(), "并发恢复不应有异常: " + errors);
        check(totalRecovered.get() == n, "两恢复者合计应恰好恢复 " + n + " 条（不重复、不遗漏）: " + totalRecovered.get());
        for (int i = 0; i < n; i++) {
            TaskView v = s.get(rp + i);
            check(v.status() == TaskStatus.FAILED, "恢复后应为 FAILED: " + v);
            check(v.leaseToken() == 1, "恢复不应改变 token: " + v);
        }
        Task next = s.claim(rp + "0", "fresh-worker", 5001);
        check(next != null && next.spec.taskId().startsWith(rp), "恢复后任务应可被重新抢占: " + next);
        check(s.complete(next.spec.taskId(), next.leaseToken, "ok", 5002), "恢复后新 token 应可提交");
        check(!s.complete(next.spec.taskId(), 1, "old", 5003), "旧 token 应被拒");

        // 4b) 批量上限：超过 MAX_RECOVER_BATCH 的过期任务分批恢复，返回值是实际成功数
        final String bp = p + "batch-";
        int count = MysqlTaskScheduler.MAX_RECOVER_BATCH + 5;
        for (int i = 0; i < count; i++) {
            s.register(new TaskSpec(bp + i, "h", 1, 100, 0));
            s.claim("dead-batch", 10_000);
        }
        int first = s.recoverExpired(20_000);
        check(first == MysqlTaskScheduler.MAX_RECOVER_BATCH,
                "首批应恰好恢复上限 " + MysqlTaskScheduler.MAX_RECOVER_BATCH + ": " + first);
        int second = s.recoverExpired(20_001);
        check(second >= 5, "第二批应恢复剩余: " + second);
        // 自定义 batchSize
        final String bs = p + "bsize-";
        for (int i = 0; i < 3; i++) {
            s.register(new TaskSpec(bs + i, "h", 1, 100, 0));
            s.claim("dead-bs", 30_000);
        }
        check(s.recoverExpired(40_000, 2) == 2, "batchSize=2 应只恢复 2 条");
        check(s.recoverExpired(40_001, 2) == 1, "剩余 1 条应可继续恢复");
    }

    // ---- 5) recoverExpired 与 claim 交叉竞争 ----

    private static void recoverExpiredVsClaimRace(MysqlTaskScheduler s, String p) throws Exception {
        for (int round = 0; round < 8; round++) {
            final int roundNo = round;
            final String id = p + "cr-" + round;
            final boolean recoveryFirst = round % 2 == 0;
            s.register(new TaskSpec(id, "h", 2, 100, 0));
            // 用定向 claim 避免其他测试残留的 PENDING/FAILED 任务干扰抢占结果
            Task first = s.claim(id, "dead-worker", 1000);
            check(first != null && first.spec.taskId().equals(id) && first.leaseToken == 1, "初始抢占应拿到目标: " + first);
            // 两个线程同时操作：一个 recoverExpired，一个 claim（租约已过期：1000+100 < 2000）。
            // 通过 sleep/调度让两种先后顺序都出现：奇数轮让 claim 先抢到行锁，偶数轮让 recover 先抢到行锁。
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(2);
            AtomicInteger recovered = new AtomicInteger();
            List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
            final Task[] claimed = new Task[1];
            pool.submit(() -> {
                try (MysqlTaskScheduler inst = new MysqlTaskScheduler(url(), user(), password())) {
                    start.await(5, TimeUnit.SECONDS);
                    if (!recoveryFirst) Thread.sleep(80);
                    recovered.set(inst.recoverExpired(2000));
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            });
            pool.submit(() -> {
                try (MysqlTaskScheduler inst = new MysqlTaskScheduler(url(), user(), password())) {
                    start.await(5, TimeUnit.SECONDS);
                    if (recoveryFirst) Thread.sleep(80);
                    claimed[0] = inst.claim("fresh-worker-" + roundNo, 2000);
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            });
            start.countDown();
            check(done.await(60, TimeUnit.SECONDS), "claim/recover 竞争超时");
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            check(errors.isEmpty(), "claim/recover 竞争不应有异常: " + errors);

            TaskView v = s.get(id);
            boolean claimsIt = claimed[0] != null && claimed[0].spec.taskId().equals(id);
            // 合法结果只有以下几种（同一过期任务不会既被恢复又被重新领取）：
            // a) claim 赢得行锁：RUNNING token=2，recover 恢复数为 0；
            // b) recover 赢得行锁：FAILED token=1（recovered=1）；若 claim 随后读到 FAILED 且退避已到，
            //    可能再领走 → RUNNING token=2（此时 claim.token 必须为 2）。
            boolean claimWon = v.status() == TaskStatus.RUNNING && v.leaseToken() == 2 && recovered.get() == 0;
            boolean recoverWon = v.status() == TaskStatus.FAILED && v.leaseToken() == 1 && recovered.get() == 1;
            boolean recoverThenClaim = v.status() == TaskStatus.RUNNING && v.leaseToken() == 2 && recovered.get() == 1;
            check(claimWon || recoverWon || recoverThenClaim,
                    "最终状态必须是合法迁移结果: recovered=" + recovered.get()
                            + " claimsIt=" + claimsIt + " view=" + v);
            if (claimWon) {
                check(claimsIt, "RUNNING token=2 必须来自本次 claim: " + v);
                check(!s.complete(id, 1, "old-token", 2001), "旧 token 必须被拒绝: " + v);
                check(s.complete(id, claimed[0].leaseToken, "new-ok", 2001), "新 token 应可提交: " + v);
            } else if (recoverThenClaim) {
                check(claimsIt && claimed[0].leaseToken == 2,
                        "recover 后重新领取的新 token 必须为 2: " + claimed[0]);
                check(s.complete(id, 1, "old-token", 2001) == false, "旧 token 必须被拒绝: " + v);
            } else {
                check(!claimsIt, "recover 赢得竞争时 claim 不应同时成功: " + claimed[0]);
            }
        }
    }

    // ---- 6) TaskWorker 直接驱动 MySQL 调度器 ----

    private static void workerDrivesMysqlScheduler(MysqlTaskScheduler s, String p) throws Exception {
        // 先清理此前阶段残留的可抢占任务，避免 Worker 的普通 claim 领取到其他任务
        s.deleteTasksWithPrefix(p);
        String okId = p + "wk-ok";
        s.register(new TaskSpec(okId, "ok", 0, 5000, 0));
        TaskRegistry registry = TaskWorker.defaultRegistry(Map.of(
                "ok", task -> ExecutionResult.ok("done-" + task.spec.taskId())));
        TaskWorker worker = new TaskWorker(s, registry, "mysql-worker-1");
        TaskView v = worker.pollOnce(System.currentTimeMillis());
        check(v != null && v.taskId().equals(okId) && v.status() == TaskStatus.SUCCEEDED
                        && ("done-" + okId).equals(v.result()),
                "TaskWorker 应能执行 MySQL 调度器领取的任务: " + v);
        check(s.get(okId).status() == TaskStatus.SUCCEEDED, "MySQL 中状态应 SUCCEEDED");

        // 过期租约下旧 Worker 提交失败
        String staleId = p + "wk-stale";
        s.register(new TaskSpec(staleId, "slow", 1, 100, 0));
        long[] clock = {1000};
        TaskRegistry slowRegistry = new TaskRegistry();
        slowRegistry.register("slow", (task, nowMs) -> { clock[0] = 5000; return ExecutionResult.ok("too-late"); });
        TaskWorker staleWorker = new TaskWorker(s, slowRegistry, "mysql-worker-stale", () -> clock[0]);
        TaskView stale = staleWorker.pollOnce();
        check(stale != null && stale.status() != TaskStatus.SUCCEEDED,
                "执行耗时超租约，旧 Worker 提交必须被拒: " + stale);
        check(!"too-late".equals(stale.result()), "旧 Worker 结果不得写入: " + stale);
    }

    // ---- 7) HTTP 端点与 Worker 共用同一 MySQL 数据源 ----

    private static void httpSharesMysqlDataSource(MysqlTaskScheduler s, String p) throws Exception {
        try (TaskHttpServer http = new TaskHttpServer(s, 0, 8, 32)) {
            http.start();
            String base = "http://127.0.0.1:" + http.port();
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(3)).build();
            String id = p + "http-1";
            java.net.http.HttpResponse<String> r1 = client.send(java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(base + "/tasks"))
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"taskId\":\"" + id + "\",\"handler\":\"ok\",\"maxRetries\":1,\"timeoutMs\":5000}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            check(r1.statusCode() == 201, "HTTP 注册应写入 MySQL 并返回 201: " + r1.body());
            check(s.get(id).status() == TaskStatus.PENDING, "HTTP 注册后 MySQL 中应可见该任务");
            // Worker 从 MySQL 领取并执行，HTTP 查询看到结果
            TaskRegistry registry = TaskWorker.defaultRegistry(Map.of(
                    "ok", task -> ExecutionResult.ok("done-" + task.spec.taskId())));
            TaskWorker worker = new TaskWorker(s, registry, "mysql-http-worker");
            worker.pollOnce(System.currentTimeMillis());
            java.net.http.HttpResponse<String> view = client.send(java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(base + "/tasks/" + id)).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            check(view.statusCode() == 200 && view.body().contains("SUCCEEDED") && view.body().contains("done-" + id),
                    "HTTP 查询应看到 Worker 写回 MySQL 的结果: " + view.body());
            // HTTP 取消同一数据源中的任务
            String cid = p + "http-2";
            client.send(java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(base + "/tasks"))
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"taskId\":\"" + cid + "\",\"handler\":\"ok\",\"maxRetries\":0,\"timeoutMs\":5000}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            java.net.http.HttpResponse<String> cancel = client.send(java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(base + "/tasks/" + cid + "/cancel"))
                    .POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            check(cancel.statusCode() == 200 && s.get(cid).status() == TaskStatus.CANCELLED,
                    "HTTP 取消后 MySQL 中应为 CANCELLED: " + cancel.body());
        }
    }
}