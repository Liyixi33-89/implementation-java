import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

public final class AqsDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /**
     * 简化 AQS：一个 state + 一个 FIFO 等待队列 + 当前持有线程。
     * 真实 AQS 队列是 CLH 变体双向队列，这里用 Deque 表达"入队/排队/唤醒"的语义。
     */
    static final class MiniAqs {
        int state;
        Thread owner;
        final Deque<Thread> queue = new ArrayDeque<>();

        synchronized void acquire() {
            while (state != 0) {           // 非公平：新线程可先尝试
                queue.addLast(Thread.currentThread());
                try {
                    wait();                // 等价 AQS 的 park
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    queue.remove(Thread.currentThread());
                    throw new IllegalStateException("interrupted while waiting");
                }
            }
            state = 1;
            owner = Thread.currentThread();
        }

        synchronized void release() {
            if (owner != Thread.currentThread() || state == 0) {
                throw new IllegalMonitorStateException("not owner");
            }
            state = 0;
            owner = null;
            Thread next = queue.pollFirst();
            if (next != null) notifyAll();   // 唤醒等待者重新竞争
        }

        synchronized int state() { return state; }
        synchronized int queued() { return queue.size(); }
    }

    public static void main(String[] args) throws Exception {
        // 1) 互斥：同一时刻只有一个线程持有
        MiniAqs lock = new MiniAqs();
        int threads = 4;
        int perThread = 2000;
        AtomicInteger counter = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    for (int j = 0; j < perThread; j++) {
                        lock.acquire();
                        try { counter.incrementAndGet(); }
                        finally { lock.release(); }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally { done.countDown(); }
            }).start();
        }
        start.countDown();
        check(done.await(10, TimeUnit.SECONDS), "并发任务超时");
        check(counter.get() == threads * perThread, "自研锁互斥失败: " + counter.get());
        check(lock.state() == 0 && lock.owner == null, "释放后 state 应为 0");

        // 2) ReentrantLock 可重入：同一线程可多次 lock 且 unlock 次数匹配
        ReentrantLock reentrant = new ReentrantLock();
        reentrant.lock();
        reentrant.lock();
        check(reentrant.getHoldCount() == 2 && reentrant.isHeldByCurrentThread(), "可重入计数错误");
        reentrant.unlock();
        check(reentrant.isHeldByCurrentThread(), "第一次 unlock 后仍应持有");
        reentrant.unlock();
        check(!reentrant.isLocked(), "全部 unlock 后应释放");

        // 3) tryLock 带超时：避免无限等待
        ReentrantLock held = new ReentrantLock();
        CountDownLatch holding = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            held.lock();
            try {
                holding.countDown();
                Thread.sleep(800);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally { held.unlock(); }
        });
        holder.start();
        check(holding.await(5, TimeUnit.SECONDS), "持锁线程未启动");
        boolean acquired = held.tryLock(100, TimeUnit.MILLISECONDS);
        check(!acquired, "锁被占用时 tryLock 应超时失败");
        boolean got = held.tryLock(2, TimeUnit.SECONDS);
        if (got) held.unlock();
        check(got, "锁释放后 tryLock 应成功");
        holder.join(5000);

        // 4) 公平锁：新线程不插队（用排队线程数近似验证）
        ReentrantLock fair = new ReentrantLock(true);
        check(fair.isFair(), "公平锁标记错误");
        List<Thread> waiters = new ArrayList<>();
        fair.lock();
        try {
            for (int i = 0; i < 3; i++) {
                Thread t = new Thread(() -> {
                    fair.lock();
                    try { /* 拿到锁即退出 */ } finally { fair.unlock(); }
                });
                waiters.add(t);
                t.start();
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (fair.getQueueLength() < 3 && System.nanoTime() < deadline) Thread.onSpinWait();
            check(fair.getQueueLength() >= 1, "应有线程在等待队列");
        } finally { fair.unlock(); }
        for (Thread t : waiters) t.join(5000);
        check(!fair.isLocked(), "全部释放后不应持锁");

        System.out.println("PASS AqsDemo: state/queue lock, reentrancy, tryLock timeout, fair queue");
    }
}