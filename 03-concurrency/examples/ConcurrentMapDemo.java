import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ConcurrentMapDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        // 1) 并发 put：多线程写入不同 key，最终大小等于总数
        ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
        int threads = 4, perThread = 1000;
        List<Thread> list = new ArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            int id = t;
            Thread thread = new Thread(() -> {
                try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                for (int i = 0; i < perThread; i++) map.put("k" + id + "-" + i, i);
            });
            list.add(thread);
            thread.start();
        }
        start.countDown();
        for (Thread t : list) t.join(5000);
        check(map.size() == threads * perThread, "并发写入大小错误: " + map.size());

        // 2) 并发计数：merge/compute 原子更新，不丢更新
        ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
        List<Thread> counters = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            Thread thread = new Thread(() -> {
                for (int i = 0; i < 5000; i++) counts.merge("hot", 1, Integer::sum);
            });
            counters.add(thread);
            thread.start();
        }
        for (Thread t : counters) t.join(5000);
        check(counts.get("hot") == 20000, "merge 并发计数错误: " + counts.get("hot"));

        // 3) computeIfAbsent：只在缺失时创建（并发下只执行一次）
        AtomicInteger creations = new AtomicInteger();
        ConcurrentHashMap<String, List<String>> index = new ConcurrentHashMap<>();
        List<Thread> creators = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            Thread thread = new Thread(() -> {
                index.computeIfAbsent("group", k -> {
                    creations.incrementAndGet();
                    return new java.util.concurrent.CopyOnWriteArrayList<>();
                }).add("x");
            });
            creators.add(thread);
            thread.start();
        }
        for (Thread t : creators) t.join(5000);
        check(creations.get() == 1, "computeIfAbsent 应只创建一次，got " + creations.get());
        check(index.get("group").size() == 4, "列表应有 4 个元素");

        // 4) putIfAbsent：已存在不覆盖
        ConcurrentHashMap<String, String> once = new ConcurrentHashMap<>();
        check(once.putIfAbsent("a", "1") == null, "首次 putIfAbsent 应返回 null");
        check("1".equals(once.putIfAbsent("a", "2")), "再次 putIfAbsent 应返回旧值");
        check("1".equals(once.get("a")), "不应被覆盖");

        // 5) 不允许 null 键/值（与 HashMap 不同）
        boolean nullRejected = false;
        try { map.put("x", null); } catch (NullPointerException expected) { nullRejected = true; }
        check(nullRejected, "ConcurrentHashMap 不允许 null 值");
        nullRejected = false;
        try { map.get(null); } catch (NullPointerException expected) { nullRejected = true; }
        check(nullRejected, "ConcurrentHashMap 不允许 null 键");

        // 6) 聚合：forEach/reduce/search 适合并发遍历（弱一致性迭代）
        AtomicInteger sum = new AtomicInteger();
        counts.forEach((k, v) -> sum.addAndGet(v));
        check(sum.get() == 20000, "forEach 汇总错误: " + sum.get());

        // 7) 复合操作必须用原子方法：先 get 再 put 的写法不是原子的
        //    这里用 compute 原子扣减，验证 4 线程共 120 次尝试只成功 100 次
        ConcurrentHashMap<String, Integer> stock = new ConcurrentHashMap<>();
        stock.put("sku", 100);
        List<Thread> buyers = new ArrayList<>();
        AtomicInteger sold = new AtomicInteger();
        for (int t = 0; t < 4; t++) {
            Thread thread = new Thread(() -> {
                for (int i = 0; i < 30; i++) {
                    boolean[] decremented = {false};
                    stock.compute("sku", (k, v) -> {
                        if (v != null && v > 0) {
                            decremented[0] = true;
                            return v - 1;
                        }
                        return v;
                    });
                    if (decremented[0]) sold.incrementAndGet();
                }
            });
            buyers.add(thread);
            thread.start();
        }
        for (Thread t : buyers) t.join(5000);
        check(stock.get("sku") == 0, "库存应恰好扣到 0: " + stock.get("sku"));
        check(sold.get() == 100, "成功次数应恰好 100: " + sold.get());

        System.out.println("PASS ConcurrentMapDemo: concurrent put, merge/compute, putIfAbsent, null rejection, atomic stock");
    }
}