import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.concurrent.atomic.LongAdder;

public final class AtomicDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        // 1) 并发自增：AtomicInteger 不丢更新；int++ 会丢（不能稳定复现，不做断言）
        AtomicInteger atomic = new AtomicInteger();
        int threads = 4, perThread = 5000;
        List<Thread> list = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                for (int j = 0; j < perThread; j++) atomic.incrementAndGet();
            });
            list.add(t);
            t.start();
        }
        for (Thread t : list) t.join(5000);
        check(atomic.get() == threads * perThread, "AtomicInteger 计数错误: " + atomic.get());

        // 2) compareAndSet：期望值匹配才更新，失败返回 false
        AtomicInteger value = new AtomicInteger(10);
        check(value.compareAndSet(10, 20), "CAS 成功应返回 true");
        check(!value.compareAndSet(10, 30), "旧期望值 CAS 应失败");
        check(value.get() == 20, "失败不应修改值");

        // 3) ABA：带版本号解决
        AtomicStampedReference<String> ref = new AtomicStampedReference<>("A", 0);
        int stamp = ref.getStamp();
        String old = ref.getReference();
        ref.compareAndSet("A", "B", stamp, stamp + 1);  // 0 -> 1
        ref.compareAndSet("B", "A", stamp + 1, stamp + 2); // 1 -> 2，值回到 A
        check(ref.getReference().equals("A") && ref.getStamp() == 2, "ABA 后值相同但版本变化");
        check(!ref.compareAndSet("A", "C", 0, 3), "用旧版本 CAS 应失败（检测到 ABA）");
        check(ref.compareAndSet("A", "C", 2, 3), "用当前版本 CAS 应成功");
        check(ref.getReference().equals("C") && ref.getStamp() == 3, "CAS 后状态错误");

        // 4) LongAdder：分段累加，适合高并发计数
        LongAdder adder = new LongAdder();
        List<Thread> adders = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread t = new Thread(() -> {
                for (int j = 0; j < 5000; j++) adder.increment();
            });
            adders.add(t);
            t.start();
        }
        for (Thread t : adders) t.join(5000);
        check(adder.sum() == 20000, "LongAdder 汇总错误: " + adder.sum());
        check(adder.sumThenReset() == 20000 && adder.sum() == 0, "sumThenReset 语义错误");

        // 5) getAndUpdate / updateAndGet 原子函数式更新
        AtomicInteger counter = new AtomicInteger(5);
        check(counter.getAndUpdate(v -> v * 2) == 5 && counter.get() == 10, "getAndUpdate 错误");
        check(counter.updateAndGet(v -> v + 1) == 11, "updateAndGet 错误");

        // 6) 原子引用：保存不可变对象引用
        record Snapshot(String value, int version) {}
        AtomicInteger version = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<Snapshot> snapshot =
                new java.util.concurrent.atomic.AtomicReference<>(new Snapshot("init", 0));
        Snapshot next = new Snapshot("next", version.incrementAndGet());
        check(snapshot.compareAndSet(snapshot.get(), next), "原子引用更新失败");
        check(snapshot.get().equals(next), "原子引用值错误");

        System.out.println("PASS AtomicDemo: AtomicInteger, CAS, ABA stamp, LongAdder, functional update, atomic reference");
    }
}