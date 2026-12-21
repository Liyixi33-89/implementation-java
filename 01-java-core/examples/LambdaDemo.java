import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class LambdaDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Order(String user, String status, int amount) {}

    public static void main(String[] args) {
        // 函数式接口：Predicate 组合
        Predicate<Order> paid = o -> "PAID".equals(o.status());
        Predicate<Order> big = o -> o.amount() >= 100;
        Predicate<Order> paidAndBig = paid.and(big);
        Order a = new Order("u1", "PAID", 150);
        Order b = new Order("u1", "PAID", 50);
        Order c = new Order("u1", "NEW", 200);
        check(paidAndBig.test(a) && !paidAndBig.test(b) && !paidAndBig.test(c), "and 组合错误");
        check(paid.or(big).negate().test(new Order("x", "NEW", 10)), "or/negate 组合错误");

        // Function：compose 先执行参数函数，andThen 后执行
        Function<Integer, Integer> doubleIt = x -> x * 2;
        Function<Integer, Integer> plusOne = x -> x + 1;
        check(doubleIt.andThen(plusOne).apply(3) == 7, "andThen 顺序错误");
        check(doubleIt.compose(plusOne).apply(3) == 8, "compose 顺序错误");

        // BiFunction 与 Supplier
        BiFunction<Integer, Integer, Integer> add = Integer::sum;
        Supplier<List<String>> newList = ArrayList::new;
        check(add.apply(2, 3) == 5 && newList.get().isEmpty(), "BiFunction/Supplier 错误");

        // 捕获局部变量必须 effectively final（改写 x 会编译失败）
        int limit = 100;
        Predicate<Order> under = order -> order.amount() < limit;
        check(under.test(b), "捕获局部变量失败");

        // 副作用：在 lambda 里改外部可变容器可以，但可读性差；用 Stream 收集更清楚
        List<String> seen = new ArrayList<>();
        Consumer<Order> collector = order -> seen.add(order.user());
        collector.accept(a);
        collector.accept(b);
        check(seen.equals(List.of("u1", "u1")), "Consumer 副作用错误");

        // 方法引用：静态、实例、构造器
        Function<String, Integer> len = String::length;
        check(len.apply("abc") == 3, "方法引用错误");

        System.out.println("PASS LambdaDemo: predicate composition, function order, capture, method refs");
    }
}