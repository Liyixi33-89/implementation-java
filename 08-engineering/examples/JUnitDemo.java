import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class JUnitDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Result(String name, boolean passed, String message) {}

    @FunctionalInterface
    interface Body {
        void run() throws Exception;
    }

    record Case(String name, Body body) {}

    /** 最小测试运行器：任一用例失败不影响其它用例，并保留失败信息。 */
    static List<Result> run(String suite, List<Case> cases) {
        List<Result> results = new ArrayList<>();
        for (Case test : cases) {
            try {
                test.body().run();
                results.add(new Result(test.name(), true, "ok"));
            } catch (Throwable failure) {
                results.add(new Result(test.name(), false,
                        failure.getClass().getSimpleName() + ": " + failure.getMessage()));
            }
        }
        return results;
    }

    static void assertEquals(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected " + expected + " but got " + actual);
        }
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }

    static void assertThrows(Class<? extends Throwable> expected, ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable actual) {
            if (expected.isInstance(actual)) return;
            throw new AssertionError("expected " + expected.getSimpleName() + " but got "
                    + actual.getClass().getSimpleName());
        }
        throw new AssertionError("expected " + expected.getSimpleName() + " but nothing was thrown");
    }

    static final class OrderRules {
        /** 订单总额（分）：数量 1..10，折扣 0..100，价格非负；溢出用 multiplyExact 显式失败。 */
        static int total(int priceCents, int quantity, int discountPercent) {
            if (priceCents < 0) throw new IllegalArgumentException("price must be >= 0");
            if (quantity < 1 || quantity > 10) throw new IllegalArgumentException("quantity must be 1..10");
            if (discountPercent < 0 || discountPercent > 100) {
                throw new IllegalArgumentException("discount must be 0..100");
            }
            int gross = Math.multiplyExact(priceCents, quantity);
            return (int) Math.round(gross * (100 - discountPercent) / 100.0);
        }
    }

    public static void main(String[] args) {
        List<Case> cases = List.of(
                new Case("正常折扣", () -> assertEquals(1800, OrderRules.total(1000, 2, 10))),
                new Case("边界最小数量", () -> assertEquals(100, OrderRules.total(100, 1, 0))),
                new Case("边界最大数量", () -> assertEquals(1000, OrderRules.total(100, 10, 0))),
                new Case("边界全折扣", () -> assertEquals(0, OrderRules.total(100, 2, 100))),
                new Case("拒绝数量 0", () -> assertThrows(IllegalArgumentException.class,
                        () -> OrderRules.total(100, 0, 0))),
                new Case("拒绝数量 11", () -> assertThrows(IllegalArgumentException.class,
                        () -> OrderRules.total(100, 11, 0))),
                new Case("拒绝负折扣", () -> assertThrows(IllegalArgumentException.class,
                        () -> OrderRules.total(100, 1, -1))),
                new Case("拒绝超过 100 的折扣", () -> assertThrows(IllegalArgumentException.class,
                        () -> OrderRules.total(100, 1, 101))),
                new Case("拒绝负价格", () -> assertThrows(IllegalArgumentException.class,
                        () -> OrderRules.total(-1, 1, 0))),
                new Case("溢出显式失败", () -> assertThrows(ArithmeticException.class,
                        () -> OrderRules.total(Integer.MAX_VALUE, 2, 0))));

        List<Result> results = run("order-rules", cases);
        List<String> failed = results.stream().filter(r -> !r.passed())
                .map(r -> r.name() + " -> " + r.message()).toList();
        check(failed.isEmpty(), "用例失败: " + failed);
        check(results.size() == 10, "用例数量不对");

        // 失败必须被报告而不是吞掉：故意错误的断言应产出失败结果
        List<Result> broken = run("broken", List.of(new Case("错误期望", () -> assertEquals(2, 1 + 2))));
        check(!broken.get(0).passed() && broken.get(0).message().contains("AssertionError"),
                "失败用例应被捕获并报告: " + broken.get(0));
        // 一个用例失败不应阻止后续用例执行
        List<Result> mixed = run("mixed", List.of(
                new Case("失败", () -> assertEquals(1, 2)),
                new Case("继续执行", () -> assertEquals(3, 1 + 2))));
        check(!mixed.get(0).passed() && mixed.get(1).passed(), "失败的用例不应中断其它用例");

        System.out.println("PASS JUnitDemo: parameterized table, boundaries, failures reported, isolation");
    }
}