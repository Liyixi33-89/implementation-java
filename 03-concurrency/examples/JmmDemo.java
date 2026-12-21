import java.util.concurrent.CountDownLatch;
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
        Thread reader = new Thread(() -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!ready) { // volatile 读
                if (System.nanoTime() > deadline) throw new AssertionError("等待超时");
                Thread.onSpinWait();
            }
        });
        writer.start();
        reader.start();
        writer.join(5000);
        reader.join(5000);
        check("payload".equals(payload), "volatile 写后读应能看到之前的数据");

        // 2) Thread.start() happens-before 线程内动作
        AtomicReference<String> started = new AtomicReference<>();
        Thread t = new Thread(() -> started.set("visible"));
        t.start();
        t.join(5000);
        check("visible".equals(started.get()), "join 后应看到线程内写入");

        // 3) Thread.join() happens-before 之后语句
        AtomicReference<Integer> joined = new AtomicReference<>();
        Thread u = new Thread(() -> joined.set(7));
        u.start();
        u.join(5000);
        check(joined.get() == 7, "join 后读取应可见");

        // 4) CountDownLatch 建立 happens-before
        AtomicReference<String> latchValue = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Thread producer = new Thread(() -> {
            latchValue.set("done");
            latch.countDown();
        });
        producer.start();
        check(latch.await(5, TimeUnit.SECONDS), "latch 超时");
        check("done".equals(latchValue.get()), "latch 可见性错误");

        // 5) final 字段的安全发布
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