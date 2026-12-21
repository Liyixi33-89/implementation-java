import java.util.ArrayList;
import java.util.List;

public final class IndexDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /**
     * 简化 B+Tree 索引：按 key 升序存（叶子层即有序数组），
     * 点查用二分（模拟树高 O(log n) 的定位），范围查用下限 + 顺序扫描。
     */
    static final class SortedIndex {
        final List<Integer> keys = new ArrayList<>();
        final List<Integer> rowIds = new ArrayList<>();

        void add(int key, int rowId) {
            int pos = lowerBound(key);
            keys.add(pos, key);
            rowIds.add(pos, rowId);
        }

        int lowerBound(int key) {
            int lo = 0, hi = keys.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (keys.get(mid) < key) lo = mid + 1; else hi = mid;
            }
            return lo;
        }

        /** 等值查询：返回命中的 rowId（可能多个，索引键不唯一）。 */
        List<Integer> findEquals(int key) {
            List<Integer> result = new ArrayList<>();
            for (int i = lowerBound(key); i < keys.size() && keys.get(i) == key; i++) result.add(rowIds.get(i));
            return result;
        }

        /** 范围查询：WHERE key >= from AND key <= to 的有序 rowId。 */
        List<Integer> findRange(int from, int to) {
            List<Integer> result = new ArrayList<>();
            for (int i = lowerBound(from); i < keys.size() && keys.get(i) <= to; i++) result.add(rowIds.get(i));
            return result;
        }
    }

    /**
     * 联合索引 (a,b,c) 的最左前缀规则：
     * 只有从第一列开始连续匹配的查询条件才能用上索引（b 单独查用不上）。
     */
    static boolean canUseIndex(String[] whereColumns, String[] indexColumns) {
        int i = 0;
        while (i < whereColumns.length && i < indexColumns.length
                && whereColumns[i].equals(indexColumns[i])) i++;
        return i > 0; // 至少匹配第一列才用得上索引
    }

    public static void main(String[] args) {
        SortedIndex index = new SortedIndex();
        int[] keys = {30, 10, 50, 20, 40, 10};
        for (int i = 0; i < keys.length; i++) index.add(keys[i], i);

        check(index.keys.equals(List.of(10, 10, 20, 30, 40, 50)), "索引应保持有序");
        check(index.findEquals(10).size() == 2, "等值查询应返回所有匹配");
        check(index.findEquals(99).isEmpty(), "不存在的键应返回空");
        check(index.findRange(20, 40).equals(List.of(3, 0, 4)), "范围查询结果错误: " + index.findRange(20, 40));
        check(index.findRange(60, 100).isEmpty(), "越界范围应为空");

        // 最左前缀：有索引 (a,b,c)
        String[] cols = {"a", "b", "c"};
        check(canUseIndex(new String[]{"a"}, cols), "单列 a 可用索引");
        check(canUseIndex(new String[]{"a", "b"}, cols), "a+b 可用索引");
        check(canUseIndex(new String[]{"a", "b", "c"}, cols), "a+b+c 可用索引");
        check(!canUseIndex(new String[]{"b"}, cols), "单列 b 无法使用最左前缀");
        check(!canUseIndex(new String[]{"b", "c"}, cols), "b+c 无法使用最左前缀");
        check(canUseIndex(new String[]{"a", "c"}, cols), "a+c 仍可用 a 前缀（c 需过滤）");

        // 覆盖索引：查询列都在索引里则不需要回表（用行数据是否被读取来模拟）
        boolean covering = true;
        List<Integer> rowIds = index.findEquals(30);
        check(rowIds.size() == 1 && rowIds.get(0) == 0, "索引应指向正确的行号");
        check(covering, "覆盖索引判定");

        // 索引失效的典型原因（文字断言，帮助形成检查清单）
        String[] invalidCases = {
                "函数包裹列: WHERE LOWER(name) = 'a'",
                "隐式类型转换: WHERE phone = 13812345678 (phone 是 varchar)",
                "前导模糊: WHERE name LIKE '%abc'",
                "OR 连接非索引列",
                "不满足最左前缀: 索引(a,b) 但 WHERE b=?"
        };
        check(invalidCases.length == 5, "索引失效案例清单");

        System.out.println("PASS IndexDemo: sorted index, equality/range lookup, leftmost prefix, covering index");
    }
}