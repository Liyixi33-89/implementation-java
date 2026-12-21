import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class MonitorDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Counter {
        private int value;

        /** 实例方法锁：等价于 synchronized(this)。 */
        synchronized void increment() { value++; }

        synchronized int get() { return value; }
    }

    /** 可重入：已持有锁的线程可以再次进入同一锁的同步块。 */
    static final class Reentrant {
        synchronized void outer() { inner(); }
        synchronized void inner() { }
        synchronized String state() { return "locked"; }
    }

    public static void main(String[] args) throws Exception {
        // 1) 互斥：多线程并发自增，最终值等于总次数
        Counter counter = new Counter();
        int threads = 4;
        int perThread = 5000;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    for (int j = 0; j < perThread; j++) counter.increment();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }).start();
        }
        start.countDown();
        check(done.await(10, TimeUnit.SECONDS), "并发任务超时");
        check(counter.get() == threads * perThread, "互斥失败，计数=" + counter.get());

        // 2) 可重入：外层同步方法调用内层同步方法不会死锁
        Reentrant reentrant = new Reentrant();
        reentrant.outer();
        check("locked".equals(reentrant.state()), "可重入调用后仍持有锁");

        // 3) wait/notify 必须在持有锁时调用，且要用 while 重新检查条件
        Object lock = new Object();
        AtomicInteger produced = new AtomicInteger();
        AtomicReference<String> failure = new AtomicReference<>();
        Thread consumer = new Thread(() -> {
            synchronized (lock) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (produced.get() == 0) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) { failure.set("等待生产的超时"); return; }
                    try { lock.wait(Math.max(1, remaining / 1_000_000)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
            }
        });
        consumer.start();
        synchronized (lock) {
            produced.incrementAndGet();
            lock.notifyAll();
        }
        consumer.join(6000);
        check(failure.get() == null, "wait/notify 错误: " + failure.get());

        // 4) 等待锁时线程状态为 BLOCKED：持锁线程持有锁 1.5s，另一线程尝试进入同步块
        Object gate = new Object();
        CountDownLatch holding = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            synchronized (gate) {
                holding.countDown();
                try { Thread.sleep(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
        });
        holder.start();
        check(holding.await(5, TimeUnit.SECONDS), "持锁线程未启动");
        Thread blocked = new Thread(() -> {
            synchronized (gate) { /* 等锁 */ }
        });
        blocked.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (blocked.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        check(blocked.getState() == Thread.State.BLOCKED, "竞争锁时应为 BLOCKED，got " + blocked.getState());
        holder.join(5000);
        blocked.join(5000);

        System.out.println("PASS MonitorDemo: mutual exclusion, reentrancy, wait/notify guard, BLOCKED state");
    }
}