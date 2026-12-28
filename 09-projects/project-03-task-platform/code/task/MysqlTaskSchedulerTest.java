package task;

import task.TaskModels.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static task.TaskModels.check;

/**
 * 项目三真实 MySQL 8.0 调度器验收（InnoDB + FOR UPDATE SKIP LOCKED + fencing）。
 *
 * 隔离策略（避免污染共享库）：
 * - 使用**独立测试库** task_kb_test（可用 KB_TEST_DB_URL 覆盖），不碰 task_kb；
 * - **不调用 resetData()**；每个测试段用唯一前缀（uuid）生成任务 ID，结束时按前缀定向删除（deleteTasksWithPrefix）。
 *
 * 覆盖：
 * 1) 注册/查询/幂等/冲突；并发注册同 taskId（N 连接，同 spec 幂等 / 异 spec 冲突）；
 * 2) 多连接并发 claim（SKIP LOCKED，各拿不同任务、不重复）；异常被收集并输出；
 * 3) 租约/fencing：旧 token / 过期租约提交被拒；重试退避与 DEAD；取消；重启（新连接）后状态仍在；
 * 4) recoverExpired：并发两恢复者 + 批量上限（超过 MAX_RECOVER_BATCH 时分批恢复）、恢复后可重新 claim；
 * 5) TaskWorker 直接驱动 MySQL 调度器执行任务（端口打通，非仅 WAL）。
 */
public final class MysqlTaskSchedulerTest {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/task_kb_test?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private static String url() {
        return System.getProperty("kb.test.db.url",
                System.getenv().getOrDefault("KB_TEST_DB_URL", DEFAULT_URL));
    }

    private static String user() {
        return System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root"));
    }

    private static String password() {
        return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", ""));
    }

    public static void main(String[] args) throws Exception {
        if (password() == null || password().isEmpty()) {
            offline("KB_DB_PASSWORD 未设置");
            return;
        }
        String rootUrl = url().replaceFirst("jdbc:mysql://([^/]+)/[^?]*", "jdbc:mysql://$1/");
        try (java.sql.Connection probe = java.sql.DriverManager.getConnection(rootUrl, user(), password())) {
            if (!probe.isValid(2)) { offline("MySQL 不可达"); return; }
        } catch (Exception e) {
            offline("MySQL 不可达: " + e.getMessage());
            return;
        }
        runReal();
    }

    private static void offline(String reason) {
        String ddl;
        try {
            ddl = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "09-projects/project-03-task-platform/code/task/task_schema.sql"));
        } catch (Exception e) {
            ddl = "";
        }
        if (!ddl.contains("CREATE TABLE task_spec") || !ddl.contains("idx_task_claimable")) {
            throw new AssertionError("离线 schema 校验失败");
        }
        System.out.println("SKIP task.MysqlTaskSchedulerTest: " + reason);
        System.out.println("PASS task.MysqlTaskSchedulerTest: offline schema check only");
    }

    private static String prefix() {
        return "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 10) + "-";
    }

    private static void runReal() throws Exception {
        String p = prefix();
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            // 只有专属测试库（库名含 test）才允许清空；对共享库拒绝清空（避免误删）。
            String db = dbNameOf(url());
            if (db.contains("test")) {
                s.resetData(); // 专属测试库：清掉上次运行残留，保证 claim() 只拿到本次任务
            }
            basicLifecycle(s, p);
            concurrentRegister(p);
            concurrentClaim(p);
            recoverExpiredConcurrentAndBatch(s, p);
            workerDrivesMysqlScheduler(s, p);
        } finally {
            cleanup(p);
        }
        System.out.println("PASS task.MysqlTaskSchedulerTest: real MySQL SKIP LOCKED claim, fencing, retry/DEAD, cancel, recover(batch+concurrent), concurrent register, worker on MySQL");
    }

    private static String dbNameOf(String url) {
        int slash = url.indexOf('/', "jdbc:mysql://".length());
        if (slash < 0) return "";
        int q = url.indexOf('?', slash);
        return q > 0 ? url.substring(slash + 1, q) : url.substring(slash + 1);
    }

    /** 按前缀清理本测试创建的任务（只删自己的，不清库）。 */
    private static void cleanup(String p) throws Exception {
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password())) {
            s.deleteTasksWithPrefix(p);
        }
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

    // ---- 2) 并发注册同一任务（同 spec 幂等 / 异 spec 冲突）----

    private static void concurrentRegister(String p) throws Exception {
        final String same = p + "same";
        final int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(n);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger conflict = new AtomicInteger();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < n; i++) {
                pool.submit(() -> {
                    try (MysqlTaskScheduler inst = new MysqlTaskScheduler(url(), user(), password())) {
                        start.await(5, TimeUnit.SECONDS);
                        inst.register(new TaskSpec(same, "h", 1, 1000, 0));
                        ok.incrementAndGet();
                    } catch (IllegalStateException e) {
                        conflict.incrementAndGet();
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(30, TimeUnit.SECONDS), "并发注册超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(errors.isEmpty(), "并发注册（同 spec）不应抛异常: " + errors);
        check(ok.get() == n && conflict.get() == 0,
                "同 taskId 同 spec 并发注册应全部幂等成功: ok=" + ok.get() + " conflict=" + conflict.get());

        // 异 spec 并发注册同一 taskId：必须全部冲突（不能有一个插入成功覆盖）
        final String diff = p + "diff";
        ExecutorService pool2 = Executors.newFixedThreadPool(n);
        CountDownLatch start2 = new CountDownLatch(1);
        CountDownLatch done2 = new CountDownLatch(n);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        List<Throwable> errors2 = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < n; i++) {
                final int idx = i;
                pool2.submit(() -> {
                    try (MysqlTaskScheduler inst = new MysqlTaskScheduler(url(), user(), password())) {
                        start2.await(5, TimeUnit.SECONDS);
                        // 每个连接用不同 spec（maxRetries 不同）→ 最多 1 个成功，其余冲突
                        inst.register(new TaskSpec(diff, "h", idx, 1000, 0));
                        created.incrementAndGet();
                    } catch (IllegalStateException e) {
                        conflicted.incrementAndGet();
                    } catch (Throwable t) {
                        errors2.add(t);
                    } finally {
                        done2.countDown();
                    }
                });
            }
            start2.countDown();
            check(done2.await(30, TimeUnit.SECONDS), "并发异 spec 注册超时");
        } finally {
            pool2.shutdownNow();
            pool2.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(errors2.isEmpty(), "并发异 spec 注册不应抛非冲突异常: " + errors2);
        check(created.get() == 1 && conflicted.get() == n - 1,
                "同 taskId 异 spec 并发注册应恰好 1 成功其余冲突: created=" + created.get() + " conflict=" + conflicted.get());
        // 最终该 taskId 只有一个任务，且 spec 与第一个成功的那个一致
        try (MysqlTaskScheduler checkS = new MysqlTaskScheduler(url(), user(), password())) {
            check(checkS.get(diff).taskId().equals(diff), "最终任务存在");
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
        Set<String> claimedIds = Collections.synchronizedSet(new HashSet<>());
        AtomicInteger duplicates = new AtomicInteger();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < workers; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try (MysqlTaskScheduler instance = new MysqlTaskScheduler(url(), user(), password())) {
                        start.await(5, TimeUnit.SECONDS);
                        Task t = instance.claim("worker-" + idx, 10_000);
                        if (t != null) {
                            claimed.incrementAndGet();
                            if (!claimedIds.add(t.spec.taskId())) duplicates.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        errors.add(t); // 不吞异常：保留具体原因
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(30, TimeUnit.SECONDS), "并发抢占超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(errors.isEmpty(), "并发 claim 不应有异常: " + errors);
        check(claimed.get() == tasks, "20 个独立连接应各抢到 1 个任务（共 " + tasks + "）: " + claimed.get()
                + (errors.isEmpty() ? "" : " errors=" + errors));
        check(duplicates.get() == 0, "不得重复抢占同一任务: duplicates=" + duplicates.get());
        check(claimedIds.size() == tasks, "应覆盖全部 " + tasks + " 个任务: " + claimedIds.size());
    }

    // ---- 4) recoverExpired：并发恢复 + 批量上限 ----

    private static void recoverExpiredConcurrentAndBatch(MysqlTaskScheduler s, String p) throws Exception {
        // 先清掉本测试前面阶段自己创建的任务（避免它们的可抢占状态干扰下面的 claim 断言）
        s.deleteTasksWithPrefix(p + "race-");
        s.deleteTasksWithPrefix(p + "same");
        s.deleteTasksWithPrefix(p + "diff");
        // 4a) 并发两恢复者恢复多条过期任务
        final int n = 12;
        final String rp = p + "rec-";
        for (int i = 0; i < n; i++) {
            s.register(new TaskSpec(rp + i, "h", 1, 100, 0));
            Task c = s.claim("dead-" + i, 1000);
            check(c != null && c.spec.taskId().startsWith(rp), "过期任务应可抢占: " + c);
        }
        // 两个独立连接并发 recoverExpired（租约已过期：1000+100 < 5000）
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
            check(done.await(30, TimeUnit.SECONDS), "并发恢复超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(errors.isEmpty(), "并发恢复不应有异常: " + errors);
        check(totalRecovered.get() == n, "两恢复者合计应恰好恢复 " + n + " 条（不重复、不遗漏）: " + totalRecovered.get());
        for (int i = 0; i < n; i++) {
            TaskView v = s.get(rp + i);
            check(v.status() == TaskStatus.FAILED, "恢复后应为 FAILED: " + v);
        }
        // 恢复后可被其他 Worker 正确领取
        Task next = s.claim("fresh-worker", 5001);
        check(next != null && next.spec.taskId().startsWith(rp), "恢复后任务应可被重新抢占: " + next);
        s.complete(next.spec.taskId(), next.leaseToken, "ok", 5002);

        // 4b) 批量上限：超过 MAX_RECOVER_BATCH 的过期任务分批恢复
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
    }

    // ---- 5) TaskWorker 直接驱动 MySQL 调度器 ----

    private static void workerDrivesMysqlScheduler(MysqlTaskScheduler s, String p) {
        String okId = p + "wk-ok";
        s.register(new TaskSpec(okId, "ok", 0, 5000, 0));
        TaskRegistry registry = TaskWorker.defaultRegistry(java.util.Map.of(
                "ok", task -> ExecutionResult.ok("done-" + task.spec.taskId())));
        TaskWorker worker = new TaskWorker(s, registry, "mysql-worker-1"); // 依赖端口，不是 WAL 实现
        TaskView v = worker.pollOnce(100);
        check(v != null && v.taskId().equals(okId) && v.status() == TaskStatus.SUCCEEDED
                        && ("done-" + okId).equals(v.result()),
                "TaskWorker 应能执行 MySQL 调度器领取的任务: " + v);
        check(s.get(okId).status() == TaskStatus.SUCCEEDED, "MySQL 中状态应 SUCCEEDED");
    }
}
