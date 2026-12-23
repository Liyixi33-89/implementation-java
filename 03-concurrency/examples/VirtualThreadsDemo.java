import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class VirtualThreadsDemo {
    private static final long WAIT_SECONDS = 5;

    public static void main(String[] args) throws Exception {
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            verifyThreadPerTask(executor);
            verifyDownstreamLimit(executor);
            verifyCooperativeCancellation(executor);
        } finally {
            executor.shutdownNow();
            check(executor.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS), "执行器未在时限内终止");
        }
        System.out.println("PASS VirtualThreadsDemo: virtual thread per task, downstream limit, cooperative cancellation");
    }

    private static void verifyThreadPerTask(ExecutorService executor) throws Exception {
        Callable<Thread> identify = Thread::currentThread;
        Set<Thread> seen = new HashSet<>();
        for (int i = 0; i < 3; i++) {
            Thread worker = executor.submit(identify).get(WAIT_SECONDS, TimeUnit.SECONDS);
            check(worker.isVirtual(), "任务必须运行在虚拟线程上");
            check(seen.add(worker), "不同任务不能复用同一个虚拟线程");
        }
    }

    private static void verifyDownstreamLimit(ExecutorService executor) throws Exception {
        int budget = 2;
        SimulatedDownstream downstream = new SimulatedDownstream(budget);
        Callable<Boolean> call = () -> downstream.call(WAIT_SECONDS);
        try {
            Future<Boolean> first = executor.submit(call);
            Future<Boolean> second = executor.submit(call);
            await(downstream.holdersEntered, "下游未达到预算上限");
            check(downstream.inFlight.get() == budget, "应有两个调用仍在占用许可");

            // 保持两个调用在途，用零等待准入验证过载，不猜测线程调度时序。
            Future<Boolean> excess = executor.submit(() -> downstream.call(0));
            check(!excess.get(WAIT_SECONDS, TimeUnit.SECONDS), "无空闲许可时必须拒绝第三个调用");

            downstream.release.countDown();
            check(first.get(WAIT_SECONDS, TimeUnit.SECONDS) && second.get(WAIT_SECONDS, TimeUnit.SECONDS),
                    "占用许可的两个调用应完成");
            check(executor.submit(call).get(WAIT_SECONDS, TimeUnit.SECONDS), "归还许可后应能再次准入");
            check(downstream.peak.get() == budget, "下游并发峰值应等于预算");
            check(downstream.inFlight.get() == 0 && downstream.permits.availablePermits() == budget,
                    "所有调用必须退出且恰好归还所占的许可");
        } finally {
            downstream.release.countDown();
        }
    }

    private static void verifyCooperativeCancellation(ExecutorService executor) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicBoolean sawInterrupt = new AtomicBoolean();
        try {
            Future<?> task = executor.submit(() -> {
                try {
                    ready.countDown();
                    await(release, "任务等待取消超时");
                } catch (InterruptedException interrupted) {
                    sawInterrupt.set(true);
                    Thread.currentThread().interrupt();
                } finally {
                    exited.countDown();
                }
            });
            // ready 确认任务已开始；即使尚未 park，await 也会响应已设置的中断标志。
            await(ready, "任务未到达可中断的等待路径");
            try {
                task.get(0, TimeUnit.NANOSECONDS);
                throw new AssertionError("未放行的任务不应返回结果");
            } catch (TimeoutException expected) {
                check(!task.isDone() && exited.getCount() == 1, "等待超时不应结束任务");
            }
            check(task.cancel(true) && task.isCancelled(), "Future 应接受取消");
            await(exited, "取消后任务没有走到退出路径");
            check(sawInterrupt.get(), "任务必须实际捕获 InterruptedException");
        } finally {
            release.countDown();
        }
    }

    private static final class SimulatedDownstream {
        private final Semaphore permits;
        private final CountDownLatch holdersEntered;
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();

        private SimulatedDownstream(int budget) {
            permits = new Semaphore(budget);
            holdersEntered = new CountDownLatch(budget);
        }

        private boolean call(long admissionSeconds) throws InterruptedException {
            if (!permits.tryAcquire(admissionSeconds, TimeUnit.SECONDS)) {
                return false;
            }
            try {
                peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                holdersEntered.countDown();
                await(release, "模拟下游等待释放超时");
                return true;
            } finally {
                inFlight.decrementAndGet();
                permits.release();
            }
        }
    }

    private static void await(CountDownLatch latch, String message) throws InterruptedException {
        check(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
