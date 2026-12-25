import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ThreadBasicsDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 演示线程生命周期：NEW → RUNNABLE → TIMED_WAITING → TERMINATED。 */
    static final class Lifecycle {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
    }

    public static void main(String[] args) throws Exception {
        // 1) 生命周期与状态
        Lifecycle lifecycle = new Lifecycle();
        Thread worker = new Thread(() -> {
            lifecycle.started.countDown();
            try {
                lifecycle.release.await(5, TimeUnit.SECONDS); // TIMED_WAITING
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { lifecycle.finished.countDown(); }
        });
        check(worker.getState() == Thread.State.NEW, "新建线程应为 NEW");
        worker.start();
        check(lifecycle.started.await(5, TimeUnit.SECONDS), "线程未启动");
        // started.countDown() 后线程可能尚未真正进入 await：等到 TIMED_WAITING 再断言，避免竞态
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (worker.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < waitDeadline) Thread.onSpinWait();
        check(worker.getState() == Thread.State.TIMED_WAITING, "等待中应为 TIMED_WAITING，got " + worker.getState());
        lifecycle.release.countDown();
        worker.join(5000);
        check(worker.getState() == Thread.State.TERMINATED, "结束后应为 TERMINATED");
        check(lifecycle.finished.getCount() == 0, "任务应已完成");

        // 2) 中断：协作式停止，不是强制杀死
        Thread sleeper = new Thread(() -> {
            try { Thread.sleep(60_000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); } // 恢复中断标志
        });
        sleeper.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (sleeper.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.onSpinWait();
        sleeper.interrupt();
        sleeper.join(3000);
        check(sleeper.getState() == Thread.State.TERMINATED, "中断后应退出");
        check(sleeper.isInterrupted(), "中断标志应保留");

        // 3) Callable + Future：有返回值与异常
        ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r);
            t.setName("demo-worker");
            t.setDaemon(true);
            return t;
        });
        try {
            Callable<Integer> sum = () -> 1 + 2 + 3;
            Future<Integer> future = pool.submit(sum);
            check(future.get(3, TimeUnit.SECONDS) == 6, "Callable 结果错误");
            Future<Integer> failing = pool.submit(() -> { throw new IllegalStateException("boom"); });
            boolean failed = false;
            try { failing.get(3, TimeUnit.SECONDS); }
            catch (ExecutionException expected) {
                failed = expected.getCause() instanceof IllegalStateException
                        && "boom".equals(expected.getCause().getMessage());
            }
            check(failed, "异常应包在 ExecutionException 中");

            // 4) 多个任务并发执行，结果顺序无关
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                int value = i;
                futures.add(pool.submit(() -> value * 10));
            }
            int total = 0;
            for (Future<Integer> f : futures) total += f.get(3, TimeUnit.SECONDS);
            check(total == 100, "并发结果汇总错误: " + total);
        } finally {
            pool.shutdownNow();
            check(pool.awaitTermination(3, TimeUnit.SECONDS), "线程池应能终止");
        }

        // 5) Runnable 共享计数器用原子类（普通 int 会丢更新）
        AtomicInteger counter = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread t = new Thread(() -> {
                for (int j = 0; j < 2000; j++) counter.incrementAndGet();
            });
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) t.join(5000);
        check(counter.get() == 8000, "并发计数错误: " + counter.get());

        // 6) sleep 释放 CPU 但不释放锁；wait 会释放锁（对比见 concurrency-monitor）
        System.out.println("PASS ThreadBasicsDemo: states, interrupt, Callable/Future, ExecutionException, atomic counter");
    }
}