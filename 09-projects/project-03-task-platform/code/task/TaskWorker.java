package task;

import task.TaskModels.*;

import java.util.Map;

/**
 * 任务执行者：按 handler 名执行，返回执行结果；支持注册内置 handler 用于演示与测试。
 * 执行者只负责执行与提交结果，租约/fencing 由 TaskScheduler 判定。
 */
public final class TaskWorker {
    private final TaskScheduler scheduler;
    private final TaskRegistry registry;
    private final String workerName;

    public TaskWorker(TaskScheduler scheduler, TaskRegistry registry, String workerName) {
        this.scheduler = scheduler;
        this.registry = registry;
        this.workerName = workerName;
    }

    public String workerName() { return workerName; }

    /** 抢占并执行一个任务；无任务可抢返回 null。 */
    public TaskView pollOnce(long nowMs) {
        Task claimed = scheduler.claim(workerName, nowMs);
        if (claimed == null) return null;
        TaskHandler handler = registry.get(claimed.spec.handler());
        ExecutionResult result;
        if (handler == null) {
            result = ExecutionResult.fatal("unknown handler: " + claimed.spec.handler());
        } else {
            try {
                result = handler.execute(claimed, nowMs);
            } catch (RuntimeException e) {
                result = ExecutionResult.retryable("exception: " + e.getMessage());
            }
        }
        if (result.success()) {
            scheduler.complete(claimed.spec.taskId(), claimed.leaseToken, result.message(), nowMs);
        } else {
            scheduler.fail(claimed.spec.taskId(), claimed.leaseToken, result.message(), result.retryable(), nowMs);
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
        System.out.println("PASS task.TaskWorker: pollOnce executes handler and submits result");
    }
}
