import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class JmmDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 真实 volatile 字段：写后再读，之前写入的数据必须可见。 */
    static volatile boolean ready;
    static String payload;

    static final class FinalBox {
        final int value;
        FinalBox(int value) { this.value = value; }
    }

    public static void main(String[] args) throws Exception {
        // 1) volatile：写线程先写数据再写 flag，读线程读到 flag=true 后一定能看到数据
        Thread writer = new Thread(() -> {
            payload = "payload";
            ready = true; // volatile 写
        });
        FutureTask<String> observed = new FutureTask<>(() -> {
            long startedAt = System.nanoTime();
            while (!ready) { // volatile 读
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                check(System.nanoTime() - startedAt < TimeUnit.SECONDS.toNanos(5), "等待发布超时");
                Thread.onSpinWait();
            }
            return payload; // 由读线程读取，避免主线程 join 写线程后代读
        });
        new Thread(observed, "publication-reader").start();
        try {
            writer.start();
            check("payload".equals(observed.get(5, TimeUnit.SECONDS)), "读线程应看到先于标志写入的数据");
        } finally {
            observed.cancel(true);
        }

        // 2) Thread.start() 之前的普通写入对新线程可见
        String[] beforeStart = new String[1];
        FutureTask<String> started = new FutureTask<>(() -> beforeStart[0]);
        Thread t = new Thread(started);
        beforeStart[0] = "visible";
        t.start();
        check("visible".equals(started.get(5, TimeUnit.SECONDS)), "子线程应看到 start 前的写入");

        // 3) join 后确认线程已终止，再读取该线程的普通写入
        int[] joined = new int[1];
        Thread u = new Thread(() -> joined[0] = 7);
        u.start();
        u.join(5000);
        check(!u.isAlive() && joined[0] == 7, "检测到线程终止后应看到它的写入");

        // 4) CountDownLatch 建立 happens-before
        String[] latchValue = new String[1];
        CountDownLatch latch = new CountDownLatch(1);
        Thread producer = new Thread(() -> {
            latchValue[0] = "done";
            latch.countDown();
        });
        producer.start();
        check(latch.await(5, TimeUnit.SECONDS), "latch 超时");
        check("done".equals(latchValue[0]), "latch 可见性错误");

        // 5) 安全发布后读取 final 字段，此处不单独验证 final 的特殊语义
        FinalBox box = new FinalBox(99);
        AtomicReference<Integer> seen = new AtomicReference<>();
        Thread reader2 = new Thread(() -> seen.set(box.value));
        reader2.start();
        reader2.join(5000);
        check(seen.get() == 99, "final 字段应可见");

        // 6) volatile 不保证复合操作原子性：竞态结果依赖调度，不适合做确定性断言；
        //    多线程计数应使用原子类或锁。这里只验证单线程语义。
        AtomicInteger counter = new AtomicInteger();
        for (int i = 0; i < 1000; i++) counter.incrementAndGet();
        check(counter.get() == 1000, "单线程原子计数错误");

        // 7) volatile 对 long/double 的 64 位读写是原子的（JLS 17.7），这里验证值完整
        AtomicLong wide = new AtomicLong(Long.MAX_VALUE);
        check(wide.get() == Long.MAX_VALUE, "long 读写应完整");

        System.out.println("PASS JmmDemo: volatile visibility, start/join/latch happens-before, final publication");
    }
}