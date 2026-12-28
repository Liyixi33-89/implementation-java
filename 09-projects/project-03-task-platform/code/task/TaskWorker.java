package task;

import task.TaskModels.*;

import java.util.Map;

/**
 * 任务执行者：按 handler 名执行，返回执行结果；支持注册内置 handler 用于演示与测试。
 * 执行者只负责执行与提交结果，租约/fencing 由 {@link TaskSchedulerApi} 的实现判定
 * （WAL 替身 `TaskScheduler` 或真实 MySQL `MysqlTaskScheduler` 都可直接驱动 Worker）。
 *
 * 时间语义：租约是否有效必须用「提交时刻」判断，不能用「领取时刻」。
 * 执行耗时可能超过租约（timeoutMs），此时旧时间会误判租约仍有效 → 任务已被新执行者抢占却提交成功。
 * 因此引入 {@link TimeSource}（默认 {@code System::currentTimeMillis}，测试可注入可控时钟），
 * 执行完成后重新取时间再提交。
 */
public final class TaskWorker {
    /** 可注入时间源：测试用可控时钟，生产用系统时钟。 */
    public interface TimeSource {
        long nowMs();

        static TimeSource system() { return System::currentTimeMillis; }
    }

    private final TaskSchedulerApi scheduler;
    private final TaskRegistry registry;
    private final String workerName;
    private final TimeSource time;

    public TaskWorker(TaskSchedulerApi scheduler, TaskRegistry registry, String workerName) {
        this(scheduler, registry, workerName, TimeSource.system());
    }

    public TaskWorker(TaskSchedulerApi scheduler, TaskRegistry registry, String workerName, TimeSource time) {
        this.scheduler = scheduler;
        this.registry = registry;
        this.workerName = workerName;
        this.time = time == null ? TimeSource.system() : time;
    }

    public String workerName() { return workerName; }

    /**
     * 抢占并执行一个任务（生产/可控时钟用）：领取用时间源的当前时刻，执行完成后**重新取时间**再提交，
     * 保证「执行耗时超过租约」时提交被拒。无任务可抢返回 null。
     */
    public TaskView pollOnce() {
        long claimAtMs = time.nowMs();
        Task claimed = scheduler.claim(workerName, claimAtMs);
        if (claimed == null) return null;
        ExecutionResult result = runHandler(claimed, claimAtMs);
        long submitAtMs = time.nowMs(); // 关键：提交时刻重新取时间，而不是沿用领取时刻
        return submit(claimed, result, submitAtMs);
    }

    /**
     * 确定性入口（测试/演示用）：逻辑时间由调用方给定，领取与提交都用同一个 nowMs。
     * 要验证「租约在提交时判定」请用 {@link #pollOnce()} + 可控 {@link TimeSource}。
     */
    public TaskView pollOnce(long nowMs) {
        Task claimed = scheduler.claim(workerName, nowMs);
        if (claimed == null) return null;
        ExecutionResult result = runHandler(claimed, nowMs);
        return submit(claimed, result, nowMs);
    }

    private ExecutionResult runHandler(Task claimed, long nowMs) {
        TaskHandler handler = registry.get(claimed.spec.handler());
        if (handler == null) return ExecutionResult.fatal("unknown handler: " + claimed.spec.handler());
        try {
            return handler.execute(claimed, nowMs);
        } catch (RuntimeException e) {
            return ExecutionResult.retryable("exception: " + e.getMessage());
        }
    }

    private TaskView submit(Task claimed, ExecutionResult result, long submitAtMs) {
        if (result.success()) {
            scheduler.complete(claimed.spec.taskId(), claimed.leaseToken, result.message(), submitAtMs);
        } else {
            scheduler.fail(claimed.spec.taskId(), claimed.leaseToken, result.message(), result.retryable(), submitAtMs);
        }
        return scheduler.get(claimed.spec.taskId());
    }

    /** 循环执行直到无任务可抢或达到上限。 */
    public int drain(long nowMs, int maxPolls) {
        int done = 0;
        for (int i = 0; i < maxPolls; i++) {
            if (pollOnce(nowMs) == null) break;
            done++;
        }
        return done;
    }

    /** 内置 handler 集合：用于演示/测试。 */
    public static TaskRegistry defaultRegistry(Map<String, java.util.function.Function<Task, ExecutionResult>> handlers) {
        TaskRegistry registry = new TaskRegistry();
        handlers.forEach((name, fn) -> registry.register(name, (task, nowMs) -> fn.apply(task)));
        return registry;
    }

    public static void main(String[] args) {
        TaskScheduler scheduler = new TaskScheduler(null);
        scheduler.register(new TaskSpec("w1", "ok", 0, 1000, 0));
        TaskRegistry registry = defaultRegistry(Map.of("ok", task -> ExecutionResult.ok("done")));
        TaskWorker worker = new TaskWorker(scheduler, registry, "worker-1");
        TaskView view = worker.pollOnce(0);
        if (view == null || view.status() != TaskStatus.SUCCEEDED || !"done".equals(view.result())) {
            throw new AssertionError("worker 应执行并成功: " + view);
        }
        if (worker.pollOnce(1000) != null) throw new AssertionError("无任务可抢时应返回 null");

        // 租约边界：执行耗时超过 timeoutMs → 提交必须被拒（不能用领取时刻判断）
        TaskScheduler s2 = new TaskScheduler(null);
        s2.register(new TaskSpec("w2", "slow", 1, 100, 0));
        long[] clock = {0};
        TaskWorker.TimeSource controllable = () -> clock[0];
        TaskRegistry slowRegistry = new TaskRegistry();
        slowRegistry.register("slow", (task, nowMs) -> {
            clock[0] = 500; // 执行耗时 500ms > timeoutMs 100ms
            return ExecutionResult.ok("too-late");
        });
        TaskWorker timed = new TaskWorker(s2, slowRegistry, "worker-2", controllable);
        TaskView late = timed.pollOnce(); // 用时间源：领取 0ms，提交 500ms
        if (late.status() == TaskStatus.SUCCEEDED) {
            throw new AssertionError("租约过期后提交必须被拒（不能用领取时刻判断）: " + late);
        }
        // 对照：相同可控时钟下若执行在租约内（50ms）则提交成功
        clock[0] = 0;
        s2.register(new TaskSpec("w3", "quick", 1, 100, 0));
        TaskRegistry quickRegistry = new TaskRegistry();
        quickRegistry.register("quick", (task, nowMs) -> {
            clock[0] = 50;
            return ExecutionResult.ok("in-time");
        });
        TaskWorker quick = new TaskWorker(s2, quickRegistry, "worker-3", controllable);
        if (quick.pollOnce().status() != TaskStatus.SUCCEEDED) {
            throw new AssertionError("租约内提交应成功");
        }
        System.out.println("PASS task.TaskWorker: pollOnce executes handler, lease judged at submit time with injectable clock");
    }
}
