package task;

import task.TaskModels.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static task.TaskModels.check;

/**
 * 项目三真实 MySQL 8.0 调度器验收（InnoDB + FOR UPDATE SKIP LOCKED + fencing）：
 * 1) 注册/查询/幂等/冲突；
 * 2) 多连接并发 claim：各自拿到不同任务、不重复、不阻塞（SKIP LOCKED）；
 * 3) 租约/fencing：旧 token / 过期租约提交被拒（条件更新 0 行）；
 * 4) 失败重试与 DEAD、取消、过期租约恢复；
 * 5) 重启（新连接）后状态仍在（真实持久化）。
 *
 * 连接参数 KB_DB_* 或 -Dkb.db.*；MySQL 不可达时 SKIP + 离线 schema 校验，不伪造结果。
 */
public final class MysqlTaskSchedulerTest {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/task_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8";

    private static String url() {
        return System.getProperty("kb.db.url", System.getenv().getOrDefault("KB_DB_URL", DEFAULT_URL));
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
        // 先探测可达性：连根路径（库可能尚未创建，由构造器 ensureDatabase 建库）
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
        try { ddl = java.nio.file.Files.readString(java.nio.file.Path.of(
                "09-projects/project-03-task-platform/code/task/task_schema.sql")); } catch (Exception e) { ddl = ""; }
        if (!ddl.contains("CREATE TABLE task_spec") || !ddl.contains("idx_task_claimable")) {
            throw new AssertionError("离线 schema 校验失败");
        }
        System.out.println("SKIP task.MysqlTaskSchedulerTest: " + reason);
        System.out.println("PASS task.MysqlTaskSchedulerTest: offline schema check only");
    }

    private static void runReal() throws Exception {
        try (MysqlTaskScheduler s = new MysqlTaskScheduler(url(), user(), password(), false)) {
            // 1) 注册/查询/幂等/冲突
            s.register(new TaskSpec("t1", "h", 1, 100, 0));
            check(s.get("t1").status() == TaskStatus.PENDING, "注册后应 PENDING");
            s.register(new TaskSpec("t1", "h", 1, 100, 0)); // 幂等
            boolean conflict = false;
            try { s.register(new TaskSpec("t1", "h", 9, 100, 0)); }
            catch (IllegalStateException e) { conflict = true; }
            check(conflict, "同 taskId 异 spec 应冲突");

            // 2) 租约/fencing：claim 后旧 token / 过期租约提交被拒
            Task c1 = s.claim("w1", 1000);
            check(c1 != null && c1.leaseToken == 1 && c1.owner.equals("w1"), "首次抢占 token 应为 1: " + c1);
            check(s.claim("w2", 1050) == null, "租约未过期不应被抢占");
            check(!s.complete("t1", 99, "wrong", 1060), "错误 token 提交应被拒");
            check(s.complete("t1", 1, "done", 1060), "租约内正确 token 应成功");
            check(s.get("t1").status() == TaskStatus.SUCCEEDED, "应 SUCCEEDED");
            check(s.claim("w3", 2000) == null, "已成功任务不可再抢占");

            // 3) 超时抢占 + 旧 token 被拒
            s.register(new TaskSpec("t2", "h", 1, 100, 0));
            Task old = s.claim("slow", 2000);
            check(old != null, "t2 首次抢占");
            Task fresh = s.claim("fast", 3000);
            check(fresh != null && fresh.leaseToken > old.leaseToken, "过期租约应可被新 worker 抢占: " + fresh);
            check(!s.complete("t2", old.leaseToken, "late", 3010), "旧 token 必须被拒");
            check(s.complete("t2", fresh.leaseToken, "ok", 3010), "新 token 应成功");

            // 4) 失败重试退避与 DEAD
            s.register(new TaskSpec("t3", "h", 1, 1000, 500));
            Task f1 = s.claim("w1", 4000);
            check(s.fail("t3", f1.leaseToken, "e1", true, 4010), "首次失败应记录");
            check(s.claim("w2", 4100) == null, "退避期内不应被抢占");
            Task f2 = s.claim("w2", 4510);
            check(f2 != null && f2.attempts == 2, "退避后可抢占 attempts=2: " + f2);
            check(s.fail("t3", f2.leaseToken, "e2", true, 4520), "第二次失败");
            check(s.get("t3").status() == TaskStatus.DEAD, "超过 maxRetries 应 DEAD: " + s.get("t3"));
            check(s.claim("w3", 99_999) == null, "DEAD 不可再抢占");

            // 5) 取消：RUNNING 取消后旧 token 被拒
            s.register(new TaskSpec("t4", "h", 0, 5000, 0));
            Task cc = s.claim("w1", 5000);
            check(s.cancel("t4", 5010), "RUNNING 可取消");
            check(!s.complete("t4", cc.leaseToken, "late", 5020), "取消后旧 token 提交被拒");
            check(!s.cancel("t4", 5030), "已取消不可重复取消");

            // 6) 过期租约恢复
            s.register(new TaskSpec("t5", "h", 1, 100, 0));
            s.claim("dead-worker", 6000);
            check(s.get("t5").status() == TaskStatus.RUNNING, "应 RUNNING");
            int recovered = s.recoverExpired(7000);
            check(recovered == 1 && s.get("t5").status() == TaskStatus.FAILED, "过期租约应标 FAILED: " + s.get("t5"));
            Task again = s.claim("w2", 7001);
            check(again != null && again.attempts == 2, "恢复后应可重新抢占");

            // 7) 重启（新连接）后真实持久化
            try (MysqlTaskScheduler reopened = new MysqlTaskScheduler(url(), user(), password(), true)) {
                check(reopened.get("t1").status() == TaskStatus.SUCCEEDED, "重开后 t1 仍 SUCCEEDED");
                check(reopened.get("t3").status() == TaskStatus.DEAD, "重开后 t3 仍 DEAD");
                check(reopened.get("t4").status() == TaskStatus.CANCELLED, "重开后 t4 仍 CANCELLED");
            }
        }

        // 8) 多连接并发 claim：20 个独立连接/实例抢 20 个任务 → 各拿不同任务、不重复
        final int tasks = 20;
        try (MysqlTaskScheduler setup = new MysqlTaskScheduler(url(), user(), password(), false)) {
            setup.resetData();
            for (int i = 0; i < tasks; i++) {
                setup.register(new TaskSpec("race-" + i, "h", 1, 10_000, 0));
            }
        }
        int workers = 20;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger claimed = new AtomicInteger();
        Set<String> claimedIds = java.util.Collections.synchronizedSet(new HashSet<>());
        AtomicInteger duplicates = new AtomicInteger();
        try {
            for (int i = 0; i < workers; i++) {
                final int idx = i;
                pool.submit(() -> {
                    // 每个 worker 独立连接 = 模拟独立实例；并发 claim 只能拿一个任务（FOR UPDATE SKIP LOCKED）
                    try (MysqlTaskScheduler instance = new MysqlTaskScheduler(url(), user(), password(), true)) {
                        start.await(5, TimeUnit.SECONDS);
                        Task t = instance.claim("worker-" + idx, 10_000);
                        if (t != null) {
                            claimed.incrementAndGet();
                            if (!claimedIds.add(t.spec.taskId())) duplicates.incrementAndGet();
                        }
                    } catch (Exception e) {
                        // 失败计数通过 claimed 不足体现
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(30, TimeUnit.SECONDS), "并发抢占超时");
            check(claimed.get() == tasks, "20 个独立连接应各抢到 1 个任务（共 " + tasks + "）: " + claimed.get());
            check(duplicates.get() == 0, "不得重复抢占同一任务: duplicates=" + duplicates.get());
            check(claimedIds.size() == tasks, "应覆盖全部 " + tasks + " 个任务: " + claimedIds.size());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        System.out.println("PASS task.MysqlTaskSchedulerTest: real MySQL SKIP LOCKED claim, fencing, retry/DEAD, cancel, recover, multi-connection");
    }
}
