package task;

import task.TaskModels.*;

import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static task.TaskModels.check;
import static task.TaskModels.viewOf;

/**
 * 任务调度器（单进程 + WAL 持久化替身）：
 * - 注册任务（幂等：同 taskId 同 spec 复用，异 spec 冲突）
 * - claim：仅 PENDING / 过期 RUNNING / 到退避时间的 FAILED 可抢占，递增 fencing token
 * - complete/fail：必须持有当前 token 且在租约内；旧 token 一律拒绝
 * - 重试：attempts 递增，超过 maxRetries → DEAD；退避后重新可抢占
 * - 取消：终态不可取消；RUNNING 中取消只标 CANCELLED，旧执行者提交被拒
 * - 超时：租约过期即可被新执行者抢占（旧执行者仍可能提交，但会被 token 拒绝）
 * - 所有状态变更写 WAL，可重开恢复
 */
public final class TaskScheduler implements TaskSchedulerApi {
    private final Path walFile;
    private final Object lock = new Object();
    private final Map<String, Task> tasks = new LinkedHashMap<>();
    private final List<String> audit = new ArrayList<>();

    public TaskScheduler(Path walFile) {
        this.walFile = walFile;
        if (walFile != null && Files.exists(walFile)) replay();
    }

    public Task register(TaskSpec spec) {
        synchronized (lock) {
            Task existing = tasks.get(spec.taskId());
            if (existing != null) {
                if (!existing.spec.equals(spec)) throw new IllegalStateException("同 taskId 不同 spec 冲突: " + spec.taskId());
                return existing;
            }
            Task created = new Task(spec);
            tasks.put(spec.taskId(), created);
            audit("REGISTER " + spec.taskId());
            appendWal("REGISTER", spec.taskId(), spec.handler(), String.valueOf(spec.maxRetries()),
                    String.valueOf(spec.timeoutMs()), String.valueOf(spec.retryBackoffMs()));
            return created;
        }
    }

    public TaskView get(String taskId) {
        synchronized (lock) {
            Task t = tasks.get(taskId);
            if (t == null) throw new IllegalStateException("任务不存在: " + taskId);
            return viewOf(t);
        }
    }

    public List<TaskView> list() {
        synchronized (lock) {
            List<TaskView> result = new ArrayList<>();
            for (Task t : tasks.values()) result.add(viewOf(t));
            return result;
        }
    }

    /** 抢占：返回带新 token 的任务副本（调用方据此执行）；无任务可抢返回 null。 */
    public Task claim(String worker, long nowMs) {
        synchronized (lock) {
            for (Task t : tasks.values()) {
                boolean claimable = switch (t.status) {
                    case PENDING -> nowMs >= t.nextRunAtMs;
                    case FAILED -> nowMs >= t.nextRunAtMs;
                    case RUNNING -> nowMs >= t.leaseDeadlineMs; // 租约过期，可被抢占（旧 token 失效）
                    default -> false;
                };
                if (!claimable) continue;
                long newToken;
                long deadline;
                try {
                    newToken = Math.incrementExact(t.leaseToken);
                    deadline = Math.addExact(nowMs, t.spec.timeoutMs());
                } catch (ArithmeticException overflow) {
                    throw new IllegalStateException("claim 计算溢出: token/deadline 超出 long 范围", overflow);
                }
                t.leaseToken = newToken;
                t.owner = worker;
                t.leaseDeadlineMs = deadline;
                t.attempts++;
                t.status = TaskStatus.RUNNING;
                t.lastError = null;
                audit("CLAIM " + t.spec.taskId() + " by " + worker + " token=" + t.leaseToken);
                appendWal("CLAIM", t.spec.taskId(), worker, String.valueOf(t.leaseToken),
                        String.valueOf(t.leaseDeadlineMs), String.valueOf(t.attempts));
                return copyForWorker(t);
            }
            return null;
        }
    }

    /** 执行者提交成功：token 必须匹配且租约有效（未过期）。 */
    public boolean complete(String taskId, long token, String result, long nowMs) {
        synchronized (lock) {
            Task t = tasks.get(taskId);
            if (t == null) throw new IllegalStateException("任务不存在: " + taskId);
            if (t.status != TaskStatus.RUNNING || t.leaseToken != token || nowMs >= t.leaseDeadlineMs) {
                audit("REJECT_COMPLETE " + taskId + " token=" + token);
                return false;
            }
            t.status = TaskStatus.SUCCEEDED;
            t.result = result;
            t.lastError = null;
            audit("COMPLETE " + taskId + " token=" + token);
            appendWal("COMPLETE", taskId, String.valueOf(token), result == null ? "" : result);
            return true;
        }
    }

    /** 执行者提交失败：token 必须匹配且租约有效；retryable 且未超重试次数则退避到 nextRunAtMs。 */
    public boolean fail(String taskId, long token, String error, boolean retryable, long nowMs) {
        synchronized (lock) {
            Task t = tasks.get(taskId);
            if (t == null) throw new IllegalStateException("任务不存在: " + taskId);
            if (t.status != TaskStatus.RUNNING || t.leaseToken != token || nowMs >= t.leaseDeadlineMs) {
                audit("REJECT_FAIL " + taskId + " token=" + token);
                return false;
            }
            t.lastError = error;
            if (retryable && t.attempts <= t.spec.maxRetries()) {
                t.status = TaskStatus.FAILED;
                t.nextRunAtMs = addExact(nowMs, t.spec.retryBackoffMs(), "fail nextRun");
                audit("FAIL_RETRY " + taskId + " attempts=" + t.attempts);
                appendWal("FAIL", taskId, String.valueOf(token), error == null ? "" : error, "true",
                        String.valueOf(t.nextRunAtMs));
            } else {
                t.status = TaskStatus.DEAD;
                audit("DEAD " + taskId + " error=" + error);
                appendWal("FAIL", taskId, String.valueOf(token), error == null ? "" : error, "false", "0");
            }
            return true;
        }
    }

    /** 取消：终态不可取消；RUNNING 取消后旧执行者提交被 token/状态拒绝。 */
    public boolean cancel(String taskId, long nowMs) {
        synchronized (lock) {
            Task t = tasks.get(taskId);
            if (t == null) throw new IllegalStateException("任务不存在: " + taskId);
            if (t.status == TaskStatus.SUCCEEDED || t.status == TaskStatus.DEAD || t.status == TaskStatus.CANCELLED) {
                return false;
            }
            t.status = TaskStatus.CANCELLED;
            t.leaseToken = Math.incrementExact(t.leaseToken); // 使在途执行者 token 失效
            audit("CANCEL " + taskId);
            appendWal("CANCEL", taskId, String.valueOf(t.leaseToken));
            return true;
        }
    }

    /** 扫描恢复：租约过期的 RUNNING 任务标回 FAILED（可重试）或 DEAD，供新执行者抢占。 */
    public int recoverExpired(long nowMs) {
        return recoverExpired(nowMs, Integer.MAX_VALUE);
    }

    @Override
    public int recoverExpired(long nowMs, int batchSize) {
        if (batchSize <= 0) throw new IllegalArgumentException("batchSize 必须为正: " + batchSize);
        synchronized (lock) {
            int recovered = 0;
            for (Task t : tasks.values()) {
                if (recovered >= batchSize) break;
                if (t.status == TaskStatus.RUNNING && nowMs >= t.leaseDeadlineMs) {
                    if (t.attempts <= t.spec.maxRetries()) {
                        t.status = TaskStatus.FAILED;
                        t.nextRunAtMs = nowMs;
                        appendWal("FAIL", t.spec.taskId(), "0", "lease expired", "true", String.valueOf(nowMs));
                    } else {
                        t.status = TaskStatus.DEAD;
                        appendWal("FAIL", t.spec.taskId(), "0", "lease expired", "false", "0");
                    }
                    recovered++;
                }
            }
            return recovered;
        }
    }

    public List<String> audit() {
        synchronized (lock) { return new ArrayList<>(audit); }
    }

    private static long addExact(long a, long b, String what) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException(what + " 溢出: " + a + " + " + b, overflow);
        }
    }

    private void audit(String message) { audit.add(message); }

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
            throw new IllegalStateException("WAL 写入失败", e);
        }
    }

    private void replay() {
        try {
            for (String line : Files.readAllLines(walFile, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                String[] p = line.split("\t", -1);
                switch (p[0]) {
                    case "REGISTER" -> tasks.putIfAbsent(p[1], new Task(new TaskSpec(p[1], p[2],
                            Integer.parseInt(p[3]), Long.parseLong(p[4]), Long.parseLong(p[5]))));
                    case "CLAIM" -> {
                        Task t = tasks.get(p[1]);
                        t.owner = p[2]; t.leaseToken = Long.parseLong(p[3]); t.leaseDeadlineMs = Long.parseLong(p[4]);
                        t.attempts = Integer.parseInt(p[5]); t.status = TaskStatus.RUNNING;
                    }
                    case "COMPLETE" -> {
                        Task t = tasks.get(p[1]);
                        t.status = TaskStatus.SUCCEEDED; t.result = p[3].isEmpty() ? null : p[3];
                    }
                    case "FAIL" -> {
                        Task t = tasks.get(p[1]);
                        t.lastError = p[3].isEmpty() ? null : p[3];
                        if ("true".equals(p[4])) { t.status = TaskStatus.FAILED; t.nextRunAtMs = Long.parseLong(p[5]); }
                        else { t.status = TaskStatus.DEAD; }
                    }
                    case "CANCEL" -> { Task t = tasks.get(p[1]); t.status = TaskStatus.CANCELLED; t.leaseToken = Long.parseLong(p[2]); }
                    default -> { }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("WAL 重放失败", e);
        }
    }

    public static void main(String[] args) throws java.io.IOException {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("task-scheduler-");
        try {
            TaskScheduler s = new TaskScheduler(dir.resolve("s.wal"));
            s.register(new TaskSpec("t1", "h", 1, 100, 0));
            Task claimed = s.claim("w1", 0);
            check(claimed != null && claimed.leaseToken == 1, "首次抢占 token 应为 1");
            check(!s.complete("t1", 2, "wrong-token", 10), "错误 token 提交应被拒");
            check(s.complete("t1", claimed.leaseToken, "done", 10), "正确 token 应成功");
            check(s.get("t1").status() == TaskStatus.SUCCEEDED, "状态应为 SUCCEEDED");
            check(s.claim("w2", 2000) == null, "已成功任务不可再抢占");
            System.out.println("PASS task.TaskScheduler: register, claim, token check, complete");
        } finally {
            java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        }
    }
}
