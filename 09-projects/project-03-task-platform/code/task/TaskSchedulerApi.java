package task;

import task.TaskModels.*;

import java.util.List;

/**
 * 任务调度器端口：WAL 替身（{@link TaskScheduler}）与真实 MySQL 实现（{@link MysqlTaskScheduler}）共享。
 * 语义一致：注册幂等/冲突、claim 递增 fencing token、complete/fail 校验 token+租约、取消、过期恢复。
 */
public interface TaskSchedulerApi {
    Task register(TaskSpec spec);

    TaskView get(String taskId);

    List<TaskView> list();

    /** 抢占一个可执行任务（PENDING/到退避的 FAILED/租约过期的 RUNNING），递增 leaseToken。 */
    Task claim(String worker, long nowMs);

    /** 提交成功：必须持有当前 token 且租约未过期，否则返回 false。 */
    boolean complete(String taskId, long token, String result, long nowMs);

    /** 提交失败：必须持有当前 token 且租约未过期；可重试且未超上限 → FAILED+退避，否则 DEAD。 */
    boolean fail(String taskId, long token, String error, boolean retryable, long nowMs);

    /** 取消：终态不可取消（返回 false）；取消使在途 token 失效。 */
    boolean cancel(String taskId, long nowMs);

    /** 扫描过期租约的 RUNNING 任务：标记 FAILED（可重试）或 DEAD，返回实际恢复数量。 */
    int recoverExpired(long nowMs);

    /**
     * 分批恢复：一次最多锁定 batchSize 行（实现可设上限），返回**本次实际成功恢复**的数量。
     * 竞争失败或被其他恢复者/claim 抢走的行不计入返回值。
     */
    default int recoverExpired(long nowMs, int batchSize) {
        throw new UnsupportedOperationException("当前调度器实现不支持分批恢复: batchSize=" + batchSize);
    }

    /**
     * 门禁入口：端口契约自检。
     * 注意：这里不引用具体实现（TaskScheduler/MysqlTaskScheduler），
     * 否则接口与实现互相依赖，门禁逐文件编译时会变成循环依赖。
     */
    static void main(String[] args) {
        TaskSpec spec = new TaskSpec("api-1", "h", 1, 1000, 0);
        Task task = new Task(spec);
        if (task.status != TaskStatus.PENDING || task.leaseToken != 0) {
            throw new AssertionError("新任务应 PENDING 且 token=0");
        }
        // 端口方法签名自检：接口必须声明这 8 个方法（WAL / MySQL 两个实现共享；recoverExpired 有单参数与分批两个重载）
        for (String name : new String[]{"register", "get", "list", "claim", "complete", "fail", "cancel", "recoverExpired"}) {
            boolean found = false;
            for (var m : TaskSchedulerApi.class.getDeclaredMethods()) {
                if (m.getName().equals(name)) { found = true; break; }
            }
            if (!found) throw new AssertionError("端口缺少方法: " + name);
        }
        TaskView view = TaskModels.viewOf(task);
        if (!view.taskId().equals("api-1") || view.status() != TaskStatus.PENDING) {
            throw new AssertionError("viewOf 映射错误: " + view);
        }
        System.out.println("PASS task.TaskSchedulerApi: port contract and model self-check");
    }
}
