package task;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务调度平台核心模型：任务注册、租约/fencing token、有限执行、重试、超时与状态机。
 * 状态：PENDING → RUNNING → SUCCEEDED / FAILED（可重试）→ DEAD（超过最大重试）
 * 过期租约可被新执行者抢占（token 递增），旧 token 的提交一律被拒绝。
 */
public final class TaskModels {
    private TaskModels() {}

    public enum TaskStatus { PENDING, RUNNING, SUCCEEDED, FAILED, DEAD, CANCELLED }

    public record TaskSpec(String taskId, String handler, int maxRetries, long timeoutMs, long retryBackoffMs) {
        public TaskSpec {
            if (taskId == null || taskId.isBlank()) throw new IllegalArgumentException("taskId 不能为空");
            if (handler == null || handler.isBlank()) throw new IllegalArgumentException("handler 不能为空");
            if (maxRetries < 0) throw new IllegalArgumentException("maxRetries 不能为负");
            if (timeoutMs <= 0) throw new IllegalArgumentException("timeoutMs 必须为正");
            // 退避时间必须非负：0 表示立即重试；负数会让 nextRunAtMs 早于当前时间，语义混乱
            if (retryBackoffMs < 0) throw new IllegalArgumentException("retryBackoffMs 不能为负");
        }
    }

    public static final class Task {
        public final TaskSpec spec;
        public TaskStatus status = TaskStatus.PENDING;
        public long leaseToken;        // fencing token：每次抢占递增
        public String owner;           // 当前执行者标识
        public long leaseDeadlineMs;   // 当前租约截止
        public int attempts;           // 已尝试次数（含首次）
        public long nextRunAtMs;       // 重试退避后可再次被抢占的时间
        public String lastError;
        public String result;

        public Task(TaskSpec spec) { this.spec = spec; }

        public boolean leaseValid(long nowMs) {
            return status == TaskStatus.RUNNING && nowMs < leaseDeadlineMs;
        }

        @Override
        public String toString() {
            return "Task[" + spec.taskId() + " " + status + " token=" + leaseToken + " owner=" + owner
                    + " attempts=" + attempts + "]";
        }
    }

    public record TaskView(String taskId, TaskStatus status, long leaseToken, String owner, int attempts,
                           long leaseDeadlineMs, long nextRunAtMs, String lastError, String result) {}

    public static TaskView viewOf(Task t) {
        return new TaskView(t.spec.taskId(), t.status, t.leaseToken, t.owner, t.attempts,
                t.leaseDeadlineMs, t.nextRunAtMs, t.lastError, t.result);
    }

    /** 执行结果：成功/失败（可重试）/不可重试。 */
    public record ExecutionResult(boolean success, boolean retryable, String message) {
        public static ExecutionResult ok(String message) { return new ExecutionResult(true, false, message); }
        public static ExecutionResult retryable(String message) { return new ExecutionResult(false, true, message); }
        public static ExecutionResult fatal(String message) { return new ExecutionResult(false, false, message); }
    }

    public interface TaskHandler {
        ExecutionResult execute(Task task, long nowMs);
    }

    public static final class TaskRegistry {
        private final Map<String, TaskHandler> handlers = new LinkedHashMap<>();

        public void register(String name, TaskHandler handler) { handlers.put(name, handler); }

        public TaskHandler get(String name) { return handlers.get(name); }
    }

    public static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        TaskSpec spec = new TaskSpec("t1", "demo", 2, 1000, 100);
        check(spec.maxRetries() == 2 && spec.timeoutMs() == 1000, "spec 字段");
        Task t = new Task(spec);
        check(t.status == TaskStatus.PENDING && t.leaseToken == 0, "初始状态");
        boolean invalid = false;
        try { new TaskSpec("", "demo", 0, 1000, 100); } catch (IllegalArgumentException e) { invalid = true; }
        check(invalid, "空 taskId 应拒绝");
        invalid = false;
        try { new TaskSpec("t2", "demo", -1, 1000, 100); } catch (IllegalArgumentException e) { invalid = true; }
        check(invalid, "负 maxRetries 应拒绝");
        invalid = false;
        try { new TaskSpec("t3", "demo", 0, 0, 100); } catch (IllegalArgumentException e) { invalid = true; }
        check(invalid, "非正 timeoutMs 应拒绝");
        invalid = false;
        try { new TaskSpec("t4", "demo", 0, 1000, -1); } catch (IllegalArgumentException e) { invalid = true; }
        check(invalid, "负 retryBackoffMs 应拒绝");
        check(new TaskSpec("t5", "demo", 0, 1000, 0).retryBackoffMs() == 0, "retryBackoffMs=0 表示立即重试，应允许");
        System.out.println("PASS task.TaskModels: spec validation, initial state");
    }
}
