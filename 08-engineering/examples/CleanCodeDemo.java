import java.util.ArrayList;
import java.util.List;

public final class CleanCodeDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 自定义异常：带错误码与可读消息，不吞异常（异常边界清晰）。 */
    static final class BusinessException extends RuntimeException {
        final String code;
        BusinessException(String code, String message) { super(message); this.code = code; }
    }

    /** 反例式命名 vs 清晰的意图命名（用方法名表达意图，而不是注释）。 */
    static final class Names {
        // 差：d 是什么？为什么减 1？
        static int d(int[] a) {
            int s = 0;
            for (int i = 0; i < a.length - 1; i++) s += a[i];
            return s / a.length;
        }

        // 好：名字说明意图；边界用参数明确
        static double averageOfFirst(int[] values, int count) {
            if (count < 0 || count > values.length) throw new IllegalArgumentException("count out of range");
            if (count == 0) throw new IllegalArgumentException("count must be positive");
            int sum = 0;
            for (int i = 0; i < count; i++) sum += values[i];
            return (double) sum / count;
        }
    }

    /** 守卫子句：提前处理非法输入，主流程保持平铺（避免深层嵌套）。 */
    static int processOrder(Integer quantity, Integer unitPrice) {
        if (quantity == null || unitPrice == null) throw new BusinessException("INVALID_ARG", "参数不能为 null");
        if (quantity <= 0) throw new BusinessException("INVALID_QUANTITY", "数量必须大于 0");
        if (unitPrice <= 0) throw new BusinessException("INVALID_PRICE", "单价必须大于 0");
        return quantity * unitPrice;
    }

    /** 异常边界：底层异常转换为业务异常（不泄露 SQL/堆栈给调用方）。 */
    static final class Repository {
        void save(String id) {
            if (id == null) throw new IllegalStateException("db driver: column id is null");
        }
    }

    static void createOrder(String id, Repository repository) {
        try {
            repository.save(id);
        } catch (RuntimeException e) {
            throw new BusinessException("ORDER_SAVE_FAILED", "订单保存失败，请稍后重试");
        }
    }

    /** 布尔参数与魔法数字：用枚举/常量替代。 */
    enum Priority { LOW, NORMAL, HIGH }

    static String priorityLabel(Priority priority) {
        return switch (priority) {
            case LOW -> "低";
            case NORMAL -> "普通";
            case HIGH -> "高";
        };
    }

    /** 长方法拆分：每个函数只做一件事、长度短、命名清晰。 */
    static final class OrderCalculator {
        int subtotal(List<Integer> prices) {
            int sum = 0;
            for (int price : prices) sum += price;
            return sum;
        }

        int discountCents(int subtotal, boolean vip) {
            return vip ? subtotal / 10 : 0;
        }

        int total(List<Integer> prices, boolean vip) {
            int subtotal = subtotal(prices);
            return subtotal - discountCents(subtotal, vip);
        }
    }

    /** 不可变与防御性拷贝：避免调用方修改内部状态。 */
    static final class OrderSnapshot {
        private final List<String> items;

        OrderSnapshot(List<String> items) { this.items = List.copyOf(items); }

        List<String> items() { return items; } // List.copyOf 返回不可变，天然防御
    }

    public static void main(String[] args) {
        // 1) 命名：差版本少算一个元素，好版本明确 count 且校验
        int[] values = {10, 20, 30};
        check(Names.d(values) == 10, "差版本把 20+10/3 算成 10？实际为 (10+20)/3=10");
        double avg = Names.averageOfFirst(values, 2);
        check(Math.abs(avg - 15.0) < 1e-9, "平均值应为 15.0: " + avg);
        boolean outOfRange = false;
        try { Names.averageOfFirst(values, 4); } catch (IllegalArgumentException e) { outOfRange = true; }
        check(outOfRange, "count 越界应报错");

        // 2) 守卫子句：非法输入提前抛出，带明确错误码
        try {
            processOrder(null, 100);
            check(false, "null 应抛异常");
        } catch (BusinessException e) {
            check(e.code.equals("INVALID_ARG"), "错误码错误: " + e.code);
        }
        try {
            processOrder(0, 100);
            check(false, "0 数量应抛异常");
        } catch (BusinessException e) {
            check(e.code.equals("INVALID_QUANTITY"), "错误码错误: " + e.code);
        }
        check(processOrder(2, 100) == 200, "正常路径结果错误");

        // 3) 异常边界：底层 SQL 异常 → 业务异常，不把内部细节暴露给调用方
        Repository repo = new Repository();
        try {
            createOrder(null, repo);
            check(false, "应转换异常");
        } catch (BusinessException e) {
            check(e.code.equals("ORDER_SAVE_FAILED"), "应转换为业务异常: " + e.code);
            check(!e.getMessage().contains("db driver"), "不应泄露底层细节: " + e.getMessage());
        }

        // 4) 优先级枚举：可读、类型安全，不用 0/1/2 魔法数字
        check(Priority.HIGH.name().equals("HIGH"), "枚举名");
        check(priorityLabel(Priority.NORMAL).equals("普通"), "标签错误");

        // 5) 长方法拆分后结果正确
        OrderCalculator calculator = new OrderCalculator();
        check(calculator.subtotal(List.of(100, 200, 300)) == 600, "小计错误");
        check(calculator.discountCents(600, true) == 60, "VIP 折扣错误");
        check(calculator.total(List.of(100, 200, 300), true) == 540, "总计错误");
        check(calculator.total(List.of(100, 200, 300), false) == 600, "非 VIP 总计错误");

        // 6) 防御性拷贝：修改原始列表不影响快照
        List<String> mutable = new ArrayList<>(List.of("a", "b"));
        OrderSnapshot snapshot = new OrderSnapshot(mutable);
        mutable.add("c");
        check(snapshot.items().size() == 2, "快照不应受外部修改影响: " + snapshot.items());
        boolean immutable = false;
        try { snapshot.items().add("d"); } catch (UnsupportedOperationException e) { immutable = true; }
        check(immutable, "返回列表应不可变");

        // 7) 不使用异常做正常控制流：用返回值/错误码表达可预期失败
        String result = processOrder(1, 100) > 0 ? "OK" : "FAILED";
        check(result.equals("OK"), "可预期分支不用异常");

        System.out.println("PASS CleanCodeDemo: naming, guard clauses, exception boundary, enum, small functions, defensive copy");
    }
}