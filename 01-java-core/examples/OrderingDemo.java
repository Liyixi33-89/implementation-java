import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

public final class OrderingDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Order(String orderNo, BigDecimal amount) {}

    /** 反例：用减法比较会因整型溢出得到错误顺序（仅用于说明，不用于业务）。 */
    static int badCompare(int a, int b) {
        return a - b;
    }

    public static void main(String[] args) {
        List<Order> orders = new ArrayList<>(List.of(
                new Order("O2", new BigDecimal("30.00")),
                new Order("O1", new BigDecimal("30.00")),
                new Order("O3", new BigDecimal("10.00"))));

        // 金额降序，同额按订单号升序：稳定、可预测
        Comparator<Order> byAmountDescThenNo = Comparator
                .comparing(Order::amount, Comparator.reverseOrder())
                .thenComparing(Order::orderNo);
        List<Order> sorted = orders.stream().sorted(byAmountDescThenNo).toList();
        check(sorted.get(0).orderNo().equals("O1") && sorted.get(1).orderNo().equals("O2")
                && sorted.get(2).orderNo().equals("O3"), "金额+单号排序错误: " + sorted);

        // 比较器应自反、对称、传递：相等比较返回 0
        check(byAmountDescThenNo.compare(orders.get(0), orders.get(1)) > 0, "O2 应排在 O1 之后");
        check(byAmountDescThenNo.compare(orders.get(0), orders.get(0)) == 0, "自反性错误");

        // 不能用 a - b：极端值会溢出导致顺序错误
        check(badCompare(Integer.MAX_VALUE, -1) < 0, "减法溢出产生错误符号（演示反例）");
        check(Integer.compare(Integer.MAX_VALUE, -1) > 0, "Integer.compare 不受溢出影响");

        // 稳定排序：金额相同的两个元素保留原始相对顺序
        List<Order> sameAmount = List.of(
                new Order("B", new BigDecimal("5")),
                new Order("A", new BigDecimal("5")));
        List<Order> byAmountOnly = sameAmount.stream()
                .sorted(Comparator.comparing(Order::amount)).toList();
        check(byAmountOnly.get(0).orderNo().equals("B"), "稳定排序应保留原相对顺序");

        // 排序规则必须与 equals 一致，否则 TreeSet 行为反常
        TreeSet<Order> set = new TreeSet<>(byAmountDescThenNo);
        set.addAll(orders);
        set.add(new Order("O1", new BigDecimal("30.00")));
        check(set.size() == 3, "TreeSet 应按比较器去重");
        check(set.first().orderNo().equals("O1"), "TreeSet 首元素错误");

        // null 处理：Comparator.nullsFirst 明确语义，避免 NPE
        List<String> withNull = new ArrayList<>();
        withNull.add("b"); withNull.add(null); withNull.add("a");
        withNull.sort(Comparator.nullsFirst(Comparator.naturalOrder()));
        check(withNull.get(0) == null && withNull.get(1).equals("a"), "nullsFirst 错误");

        // 注意：Comparator 依赖字段时字段不应可变，否则集合结构被破坏
        System.out.println("PASS OrderingDemo: comparator chain, overflow, stability, TreeSet consistency");
    }
}