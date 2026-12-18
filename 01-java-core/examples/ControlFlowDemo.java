import java.math.BigDecimal;
import java.util.List;

public final class ControlFlowDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Line(String sku, int quantity, BigDecimal price) {}

    /** 校验失败立即返回，避免多层嵌套；空集合也要给出确定结果。 */
    static BigDecimal total(List<Line> lines) {
        if (lines == null || lines.isEmpty()) return BigDecimal.ZERO;
        BigDecimal sum = BigDecimal.ZERO;
        for (Line line : lines) {
            if (line == null) throw new IllegalArgumentException("明细为空");
            if (line.quantity() <= 0) throw new IllegalArgumentException("数量必须大于 0");
            if (line.price() == null || line.price().signum() < 0) throw new IllegalArgumentException("价格非法");
            sum = sum.add(line.price().multiply(BigDecimal.valueOf(line.quantity())));
        }
        return sum;
    }

    static String grade(int score) {
        if (score < 0 || score > 100) throw new IllegalArgumentException("分数越界");
        return switch (score / 10) {
            case 10, 9 -> "A";
            case 8 -> "B";
            case 7, 6 -> "C";
            default -> "D";
        };
    }

    static int count(int from, int to, int step) {
        if (step <= 0 || from > to) throw new IllegalArgumentException("步长或区间非法");
        int count = 0;
        for (long value = from; value <= to; value += step) count++; // 用 long 避免 near MAX_VALUE 时回绕
        return count;
    }

    public static void main(String[] args) {
        check(total(List.of()).signum() == 0, "空输入应为 0");
        check(total(null).signum() == 0, "null 输入应为 0");
        check(total(List.of(new Line("A", 2, new BigDecimal("1.50")))).compareTo(new BigDecimal("3.00")) == 0, "合计错误");
        boolean rejected = false;
        try { total(List.of(new Line("A", 0, BigDecimal.ONE))); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "数量为 0 应被拒绝");
        rejected = false;
        try { grade(101); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "越界分数应被拒绝");
        check("A".equals(grade(95)) && "D".equals(grade(59)), "分支映射错误");
        check(count(1, 10, 3) == 4, "循环计数错误：1,4,7,10");
        check(count(Integer.MAX_VALUE - 2, Integer.MAX_VALUE, 1) == 3, "大数区间不应回绕");
        rejected = false;
        try { count(1, 10, 0); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "步长 0 应被拒绝");
        System.out.println("PASS ControlFlowDemo: guard, empty input, switch, loop termination");
    }
}