import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class JvmMemoryDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Box {
        int value;
        Box(int value) { this.value = value; }
    }

    /** 受控深度：用来验证线程栈帧独立，不依赖递归到溢出。 */
    static int depth(int current) {
        if (current >= 2000) return current;
        return depth(current + 1);
    }

    /** 无界递归：用于验证 StackOverflowError 发生在栈空间耗尽时。 */
    static int infinite(int n) {
        return infinite(n + 1);
    }

    public static void main(String[] args) throws Exception {
        // 1) 栈：每个线程有独立栈帧，互不干扰
        AtomicInteger d1 = new AtomicInteger();
        AtomicInteger d2 = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        Thread t1 = new Thread(() -> {
            try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            d1.set(depth(0));
        });
        Thread t2 = new Thread(() -> {
            try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            d2.set(depth(0));
        });
        t1.start();
        t2.start();
        start.countDown();
        t1.join(5000);
        t2.join(5000);
        check(d1.get() == 2000 && d2.get() == 2000, "每个线程应能独立递归到同一深度");

        // 2) 栈空间耗尽：StackOverflowError 在独立线程里触发并捕获，不影响主线程
        AtomicReference<Throwable> overflow = new AtomicReference<>();
        Thread deep = new Thread(() -> {
            try { infinite(0); } catch (Throwable t) { overflow.set(t); }
        });
        deep.start();
        deep.join(5000);
        check(overflow.get() instanceof StackOverflowError, "无限递归应抛 StackOverflowError，got " + overflow.get());

        // 3) 堆：对象在堆上，引用可跨线程共享（经 latch 建立可见性）
        Box box = new Box(1);
        CountDownLatch written = new CountDownLatch(1);
        Thread writer = new Thread(() -> {
            box.value = 42;
            written.countDown();
        });
        writer.start();
        check(written.await(5, TimeUnit.SECONDS), "写入线程未完成");
        writer.join(5000);
        check(box.value == 42, "堆上对象修改应可见");

        // 4) 方法区/元空间：同一个类的 Class 对象全局唯一
        check(Box.class == box.getClass(), "Class 对象应唯一");
        check(Box.class.getName().equals("JvmMemoryDemo$Box"), "类名应从元数据读取");

        // 5) 运行时内存可观测：maxMemory > 0；直接内存独立于堆
        long max = Runtime.getRuntime().maxMemory();
        check(max > 0, "maxMemory 应大于 0");
        ByteBuffer direct = ByteBuffer.allocateDirect(1024);
        check(direct.isDirect() && direct.capacity() == 1024, "直接缓冲区应使用堆外内存");
        direct.clear();

        // 6) 局部变量在线程栈上：不同线程的同名局部变量互不覆盖
        AtomicInteger localSeen = new AtomicInteger();
        Runnable task = new Runnable() {
            @Override public void run() {
                int local = Thread.currentThread().getName().length();
                localSeen.addAndGet(local);
            }
        };
        Thread a = new Thread(task, "A");
        Thread b = new Thread(task, "BB");
        a.start();
        b.start();
        a.join(5000);
        b.join(5000);
        check(localSeen.get() == 3, "线程局部变量应互不影响");

        System.out.println("PASS JvmMemoryDemo: thread stack isolation, StackOverflowError, heap sharing, class metadata, direct memory");
    }
}