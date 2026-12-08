import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ThreadPoolDemo {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger finished = new AtomicInteger();
        AtomicInteger names = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 2, 1, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(1),
                task -> new Thread(task, "business-" + names.incrementAndGet()),
                new ThreadPoolExecutor.AbortPolicy());
        Runnable blocked = () -> {
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("等待超时");
                finished.incrementAndGet();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        };
        try {
            pool.execute(blocked);
            pool.execute(finished::incrementAndGet);
            pool.execute(blocked);
            check(started.await(3, TimeUnit.SECONDS), "两个 Worker 未启动");
            check(pool.getQueue().size() == 1, "应有一个排队任务");
            boolean rejected = false;
            try { pool.execute(() -> {}); }
            catch (RejectedExecutionException expected) { rejected = true; }
            check(rejected, "第 4 个任务应被拒绝");
        } finally {
            release.countDown();
            pool.shutdown();
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) pool.shutdownNow();
        }
        check(pool.isTerminated() && finished.get() == 3, "退出或任务数错误");
        System.out.println("PASS ThreadPoolDemo: core -> queue -> max -> reject -> terminate");
    }
}
