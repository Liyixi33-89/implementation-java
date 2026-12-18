import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public final class MapDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        Map<String, Integer> stock = new HashMap<>();
        stock.put("A", 3);
        stock.merge("A", 2, Integer::sum);
        stock.putIfAbsent("B", 5);
        stock.putIfAbsent("B", 99);
        check(stock.get("A") == 5 && stock.get("B") == 5, "merge / putIfAbsent 语义错误");

        // 去重时显式检测冲突，而不是默默覆盖
        Map<String, String> byOrderNo = new HashMap<>();
        byOrderNo.put("O1", "v1");
        String previous = byOrderNo.putIfAbsent("O1", "v2");
        check("v1".equals(previous), "重复键应被检测出来");

        // HashMap 允许一个 null 键和 null 值；Map.of 不允许
        stock.put(null, 1);
        stock.put("N", null);
        check(stock.containsKey("N") && stock.get("N") == null, "null 值存在但 get 为 null");
        boolean rejected = false;
        try { Map.of("k", null); } catch (NullPointerException expected) { rejected = true; }
        check(rejected, "Map.of 不允许 null 值");

        // 只读视图避免对外暴露可变状态；copyOf 不接受 null 键/值
        Map<String, Integer> readOnly = Map.copyOf(Map.of("A", 1));
        rejected = false;
        try { readOnly.put("Z", 1); } catch (UnsupportedOperationException expected) { rejected = true; }
        check(rejected, "copyOf 结果不可修改");
        rejected = false;
        try { Map.copyOf(stock); } catch (NullPointerException expected) { rejected = true; }
        check(rejected, "含 null 的 Map 不能 copyOf");

        // 集合去重与哈希冲突无关：冲突仍靠 equals 判断
        Set<String> codes = new TreeSet<>(Set.of("b", "a", "c"));
        check(codes.iterator().next().equals("a"), "TreeSet 排序错误");

        // 统计重复次数
        Map<String, Integer> counts = new HashMap<>();
        for (String v : new String[]{"x", "y", "x"}) counts.merge(v, 1, Integer::sum);
        check(counts.get("x") == 2 && counts.get("y") == 1, "merge 统计错误");
        System.out.println("PASS MapDemo: merge, putIfAbsent, null semantics, immutable view");
    }
}