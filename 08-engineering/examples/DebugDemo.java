import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

public final class DebugDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Line(String sku, int quantity) {}

    record Bug(String id, String symptom, String reproduction, String rootCause, String fix, String boundary) {}

    /** 修复前：数量为 0 的行会进入结果并导致后续总额错误。 */
    static List<Line> filterBroken(List<Line> lines) {
        List<Line> result = new ArrayList<>();
        for (Line line : lines) {
            if (line.quantity() >= 0) result.add(line);
        }
        return result;
    }

    /** 修复后：拒绝数量 <= 0，并给出明确错误。 */
    static List<Line> filterFixed(List<Line> lines) {
        List<Line> result = new ArrayList<>();
        for (Line line : lines) {
            if (line == null) throw new IllegalArgumentException("line must not be null");
            if (line.quantity() <= 0) throw new IllegalArgumentException("quantity must be > 0: " + line);
            result.add(line);
        }
        return result;
    }

    static int total(List<Line> lines) {
        return lines.stream().mapToInt(Line::quantity).sum();
    }

    /** 复现：固定输入 + 可观察输出，便于写成测试与回归。 */
    static String reproduce() {
        List<Line> input = List.of(new Line("A", 2), new Line("B", 0), new Line("C", 3));
        return "input=" + input + " brokenTotal=" + total(filterBroken(input))
                + " expectedTotal=5";
    }

    public static void main(String[] args) {
        // 1) 复现：同一输入在修复前得到错误结果
        List<Line> input = List.of(new Line("A", 2), new Line("B", 0), new Line("C", 3));
        check(total(filterBroken(input)) == 5, "修复前应复现数量 0 混入的 bug");
        check(filterBroken(input).size() == 3, "修复前包含 quantity=0 的行");

        // 2) 修复前失败、修复后通过：同一组质量断言覆盖前后
        boolean failedBefore = false;
        try {
            check(filterBroken(input).stream().allMatch(l -> l.quantity() > 0), "所有行必须数量为正");
        } catch (AssertionError expected) {
            failedBefore = true;
        }
        check(failedBefore, "修复前不应通过质量断言");
        List<Line> clean = List.of(new Line("A", 2), new Line("C", 3));
        check(filterFixed(clean).stream().allMatch(l -> l.quantity() > 0)
                && filterFixed(clean).size() == 2, "修复后合法输入应保留");
        boolean rejectedZero = false;
        try {
            filterFixed(input); // 含 quantity=0 的原始输入应被拒绝而不是静默过滤
        } catch (IllegalArgumentException expected) {
            rejectedZero = true;
        }
        check(rejectedZero, "修复后遇到非法行应显式拒绝");

        // 3) 回归边界：修复不能破坏正常输入
        check(filterFixed(List.of()).isEmpty(), "空输入应返回空");
        check(filterFixed(List.of(new Line("A", 1))).size() == 1, "单行合法应保留");
        boolean rejected = false;
        try {
            filterFixed(List.of(new Line("A", -1)));
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "负数应被拒绝");
        rejected = false;
        try {
            filterFixed(java.util.Arrays.asList(new Line("A", 1), null));
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "null 行应被拒绝");

        // 4) 根因证据：记录症状、复现、根因、修复与边界（可写进复盘）
        Bug evidence = new Bug("BUG-001", "总额统计把数量 0 计入明细数",
                reproduce(), "过滤条件 >= 0 允许了 0", "改为 > 0 并拒绝非法行",
                "空输入、负数、null 行、正常边界");
        check(evidence.reproduction().contains("expectedTotal=5"), "复现证据应可读");
        check(evidence.fix().contains("> 0"), "根因/修复描述应指向具体条件");

        // 5) 调试过程的最小原则：先写失败测试，再修复，再验证边界
        check(total(filterFixed(clean)) == 5, "修复后合法输入的总额应与期望一致");

        System.out.println("PASS DebugDemo: reproduce, before/after assertions, boundary regression, bug evidence");
    }
}