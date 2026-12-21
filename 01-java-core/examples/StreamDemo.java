import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class StreamDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Order(String user, String status, BigDecimal amount) {}

    public static void main(String[] args) {
        List<Order> orders = List.of(
                new Order("u1", "PAID", new BigDecimal("30.00")),
                new Order("u1", "NEW", new BigDecimal("20.00")),
                new Order("u2", "PAID", new BigDecimal("50.00")),
                new Order("u2", "PAID", new BigDecimal("10.00")));
        List<Order> snapshot = List.copyOf(orders);

        // 按用户汇总额：显式 merge 策略（这里用 reduce 保持 BigDecimal 精度）
        Map<String, BigDecimal> totals = orders.stream().collect(Collectors.groupingBy(
                Order::user,
                Collectors.reducing(BigDecimal.ZERO, Order::amount, BigDecimal::add)));
        check(totals.get("u1").compareTo(new BigDecimal("50.00")) == 0, "u1 汇总错误");
        check(totals.get("u2").compareTo(new BigDecimal("60.00")) == 0, "u2 汇总错误");

        // 只统计已支付，过滤后再聚合
        Map<String, BigDecimal> paidTotals = orders.stream()
                .filter(o -> "PAID".equals(o.status()))
                .collect(Collectors.groupingBy(Order::user,
                        Collectors.reducing(BigDecimal.ZERO, Order::amount, BigDecimal::add)));
        check(paidTotals.get("u1").compareTo(new BigDecimal("30.00")) == 0, "已支付过滤错误");
        check(paidTotals.get("u2").compareTo(new BigDecimal("60.00")) == 0, "u2 已支付汇总错误");

        // toMap 的重复键必须显式处理；不写 merge 会抛 IllegalStateException
        boolean duplicateRejected = false;
        try {
            orders.stream().collect(Collectors.toMap(Order::user, Order::amount));
        } catch (IllegalStateException expected) {
            duplicateRejected = true;
        }
        check(duplicateRejected, "重复键未显式策略应报错");
        Map<String, BigDecimal> latest = orders.stream().collect(Collectors.toMap(
                Order::user, Order::amount, (first, second) -> second));
        check(latest.get("u2").compareTo(new BigDecimal("10.00")) == 0, "重复键 merge 策略错误");

        // 排序与取前缀
        List<String> topUsers = orders.stream()
                .sorted(Comparator.comparing((Order o) -> o.amount()).reversed())
                .map(Order::user)
                .distinct()
                .limit(2)
                .toList();
        check(topUsers.equals(List.of("u2", "u1")), "排序/去重/limit 错误");

        // 原始集合不被 Stream 修改
        check(orders.equals(snapshot), "Stream 不应修改原始集合");
        // toList 结果不可修改
        boolean immutable = false;
        try { topUsers.add("x"); } catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "toList 结果应不可变");

        long newCount = orders.stream().filter(o -> "NEW".equals(o.status())).count();
        check(newCount == 1, "count 错误");

        System.out.println("PASS StreamDemo: groupingBy, explicit merge, sorted, immutable result");
    }
}