import java.util.LinkedHashMap;
import java.util.Map;

public final class LruDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 访问顺序 + removeEldestEntry 实现有限容量 LRU；非线程安全。 */
    static final class LruCache<K, V> extends LinkedHashMap<K, V> {
        private final int capacity;
        LruCache(int capacity) {
            super(16, 0.75f, true);
            if (capacity <= 0) throw new IllegalArgumentException("容量必须为正");
            this.capacity = capacity;
        }
        @Override protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            return size() > capacity;
        }
    }

    public static void main(String[] args) {
        LruCache<String, Integer> cache = new LruCache<>(3);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("c", 3);
        check(cache.keySet().toString().equals("[a, b, c]"), "初始顺序错误: " + cache.keySet());

        // 命中更新访问顺序：a 变为最近使用
        check(cache.get("a") == 1, "a 应命中");
        check(cache.keySet().toString().equals("[b, c, a]"), "命中后顺序应更新: " + cache.keySet());

        // 插入第 4 项：淘汰最久未使用 b
        cache.put("d", 4);
        check(!cache.containsKey("b"), "b 应被淘汰");
        check(cache.size() == 3, "容量应为 3");
        check(cache.keySet().toString().equals("[c, a, d]"), "淘汰后顺序错误: " + cache.keySet());

        // get 不存在返回 null；put 已存在不会改变容量且更新顺序
        check(cache.get("missing") == null, "缺失 key 应返回 null");
        cache.put("c", 33);
        check(cache.get("c") == 33 && cache.size() == 3, "覆盖不应增加容量");
        check(cache.keySet().toString().equals("[a, d, c]"), "覆盖后应成为最近使用: " + cache.keySet());

        // 插入新 key 淘汰最旧 a
        cache.put("e", 5);
        check(!cache.containsKey("a") && cache.size() == 3, "a 应被淘汰");

        // 非线程安全：并发读写需要外部同步或改用 ConcurrentHashMap + 其他策略
        boolean rejected = false;
        try { new LruCache<String, Integer>(0); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "容量 0 应被拒绝");

        System.out.println("PASS LruDemo: access order, eviction, overwrite, capacity");
    }
}