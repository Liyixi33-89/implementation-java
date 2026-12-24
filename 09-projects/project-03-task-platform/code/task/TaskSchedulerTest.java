package task;

import task.TaskModels.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static task.TaskModels.check;

/**
 * 调度器专项验收：租约/fencing、重试退避与 DEAD、取消、超时抢占、并发抢占互斥、WAL 重放恢复。
 */
public final class TaskSchedulerTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("task-sched-");
        try {
            leaseAndFencing(dir.resolve("lease"));
            retryAndDead(dir.resolve("retry"));
            cancelSemantics(dir.resolve("cancel"));
            timeoutPreemption(dir.resolve("preempt"));
            concurrentClaimExclusive(dir.resolve("race"));
            recoverExpiredLeases(dir.resolve("recover"));
            walReplay(dir.resolve("wal"));
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
        System.out.println("PASS task.TaskSchedulerTest: lease/fencing, retry/backoff/dead, cancel, preemption, mutual exclusion, recover, WAL");
    }

    private static TaskScheduler scheduler(Path dir) {
        return new TaskScheduler(dir.resolve("sched.wal"));
    }

    private static void leaseAndFencing(Path dir) {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("t1", "h", 1, 100, 0));
        Task first = s.claim("w1", 0);
        check(first != null && first.leaseToken == 1, "首次抢占 token 应为 1");
        check(null == s.claim("w2", 50), "租约未过期不应被抢占");
        Task second = s.claim("w2", 100);
        check(second != null && second.leaseToken == 2 && second.owner.equals("w2"), "过期后可抢占且 token 递增");
        check(!s.complete("t1", 1, "stale", 100), "旧 token 提交必须被拒绝");
        check(!s.complete("t1", 2, "late", 200), "租约已过期的 token 提交也应被拒绝");
        check(s.complete("t1", 2, "ok", 150), "当前 token 在租约内提交应成功");
        check(!s.complete("t1", 2, "dup", 150), "已成功任务不得重复提交");
    }

    private static void retryAndDead(Path dir) {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("r1", "h", 2, 1000, 500));
        Task c1 = s.claim("w1", 0);
        check(s.fail("r1", c1.leaseToken, "e1", true, 10), "首次失败应记录");
        check(s.claim("w2", 100) == null, "退避期内不应被抢占");
        Task c2 = s.claim("w2", 510);
        check(c2 != null && c2.attempts == 2, "退避后可抢占，attempts 应为 2");
        check(s.fail("r1", c2.leaseToken, "e2", true, 520), "第二次失败");
        Task c3 = s.claim("w3", 1020);
        check(c3 != null && c3.attempts == 3, "第三次尝试");
        // attempts=3 > maxRetries(2) → 第三次失败直接 DEAD
        check(s.fail("r1", c3.leaseToken, "e3", true, 1030), "第三次失败应记录");
        check(s.get("r1").status() == TaskStatus.DEAD, "超过重试上限应 DEAD: " + s.get("r1"));
        check(s.claim("w4", 99_999) == null, "DEAD 任务不可再抢占");
    }

    private static void cancelSemantics(Path dir) {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("c1", "h", 1, 1000, 0));
        Task claimed = s.claim("w1", 0);
        check(s.cancel("c1", 10), "RUNNING 可取消");
        check(!s.complete("c1", claimed.leaseToken, "late", 20), "取消后旧执行者提交被拒");
        check(!s.cancel("c1", 30), "已取消不可重复取消");
        check(s.claim("w2", 2000) == null, "已取消任务不可再抢占");
    }

    private static void timeoutPreemption(Path dir) {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("p1", "h", 1, 100, 0));
        Task slow = s.claim("slow-worker", 0);
        check(slow != null, "slow 抢占");
        Task fast = s.claim("fast-worker", 500);
        check(fast != null && fast.leaseToken > slow.leaseToken, "超时后应可被新 worker 抢占");
        check(!s.complete("p1", slow.leaseToken, "too-late", 550), "超时旧 worker 不得提交");
        check(s.complete("p1", fast.leaseToken, "ok", 550), "新 worker 应成功提交");
        check(s.get("p1").attempts() == 2, "attempts 应记录 2 次");
    }

    private static void concurrentClaimExclusive(Path dir) throws Exception {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("x1", "h", 1, 10_000, 0));
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        if (s.claim("w" + idx, 1000) != null) winners.incrementAndGet();
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(10, TimeUnit.SECONDS), "并发抢占超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(winners.get() == 1, "同一任务并发抢占只能有 1 个赢家: " + winners.get());
        check(s.get("x1").leaseToken() == 1, "token 应只递增 1 次: " + s.get("x1").leaseToken());
    }

    private static void recoverExpiredLeases(Path dir) {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("e1", "h", 1, 100, 0));
        s.claim("dead-worker", 0); // 不回滚、不提交
        check(s.get("e1").status() == TaskStatus.RUNNING, "应停在 RUNNING");
        int recovered = s.recoverExpired(1000);
        check(recovered == 1 && s.get("e1").status() == TaskStatus.FAILED, "过期租约应标 FAILED 可重试: " + s.get("e1"));
        Task again = s.claim("w2", 1001);
        check(again != null && again.attempts == 2, "恢复后应可被重新抢占");
        // 用另一个任务验证超过重试上限时过期 → DEAD
        s.register(new TaskSpec("e2", "h", 0, 100, 0));
        s.claim("dead-worker", 0); // e1 仍 RUNNING 已过期，会先被抢占；用独立调度器更清晰
        TaskScheduler s2 = scheduler(dir.resolve("second"));
        s2.register(new TaskSpec("e3", "h", 0, 100, 0));
        s2.claim("w", 0);
        check(s2.recoverExpired(200) == 1 && s2.get("e3").status() == TaskStatus.DEAD,
                "超过重试上限的过期租约应 DEAD: " + s2.get("e3"));
    }

    private static void walReplay(Path dir) {
        TaskScheduler s = scheduler(dir);
        s.register(new TaskSpec("w1", "h", 1, 1000, 0));
        Task t = s.claim("w", 0);
        s.complete("w1", t.leaseToken, "done", 10);
        s.register(new TaskSpec("w2", "h", 1, 1000, 0));
        Task t2 = s.claim("w", 20);
        s.fail("w2", t2.leaseToken, "err", false, 30);

        TaskScheduler reopened = scheduler(dir);
        check(reopened.get("w1").status() == TaskStatus.SUCCEEDED && "done".equals(reopened.get("w1").result()),
                "重放后 w1 应 SUCCEEDED 且保留结果");
        check(reopened.get("w2").status() == TaskStatus.DEAD, "重放后 w2 应 DEAD");
        check(reopened.list().size() == 2, "重放后任务数应为 2");
    }
}
