import java.util.HashMap;

public final class HashMapDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 与 JDK HashMap.hash 相同的扰动函数：高位参与低位寻址，减少冲突。 */
    static int spread(int h) {
        return h ^ (h >>> 16);
    }

    /** 容量必须是 2 的幂，所以可以用 (n - 1) & hash 代替取模。 */
    static int bucket(int hash, int capacity) {
        return (capacity - 1) & hash;
    }

    /** HashMap.tableSizeFor 的行为：向上取最近的 2 的幂，最小 1。 */
    static int tableSizeFor(int cap) {
        int n = cap - 1;
        n |= n >>> 1;
        n |= n >>> 2;
        n |= n >>> 4;
        n |= n >>> 8;
        n |= n >>> 16;
        return (n < 0) ? 1 : n + 1;
    }

    public static void main(String[] args) {
        check(spread(0) == 0, "0 扰动后仍为 0");
        int h1 = "FB".hashCode();
        int h2 = "Ea".hashCode();
        check(h1 == h2, "示例字符串哈希冲突");
        check(spread(h1) == spread(h2), "相同 hashCode 扰动后仍相同");

        // 容量为 2 的幂时，(n-1)&hash 与 hash%n 等价，且不会出现 hash 为负导致取模为负
        int cap = 16;
        check(bucket(100, cap) == 100 % cap, "2 的幂下位运算与取模等价");
        check(bucket(-1, cap) >= 0, "位运算不会得到负下标");

        check(tableSizeFor(1) == 1 && tableSizeFor(17) == 32, "容量向上取整错误");

        // 默认负载因子 0.75：阈值 = 容量 * 0.75，达到阈值触发扩容
        HashMap<Integer, Integer> map = new HashMap<>(16);
        int threshold = 16 * 3 / 4;
        for (int i = 0; i < threshold; i++) map.put(i, i);
        check(map.size() == 12, "阈值数量错误");

        // 树化阈值 8、退化阈值 6、最小树化容量 64 是 JDK 常量，不要求全部演示
        // 这里只验证：碰撞很多时仍能正确取值（不能证明线程安全）
        HashMap<String, Integer> collisions = new HashMap<>();
        for (int i = 0; i < 100; i++) collisions.put("k" + i, i);
        check(collisions.get("k99") == 99 && collisions.size() == 100, "大量键后取值错误");

        // 并发写入不是线程安全的：这里只演示 size 在单线程下可预期，不构造并发竞态
        check(new HashMap<>(collisions).size() == 100, "拷贝后大小应一致");
        System.out.println("PASS HashMapDemo: spread, bucket, tableSizeFor, threshold");
    }
}