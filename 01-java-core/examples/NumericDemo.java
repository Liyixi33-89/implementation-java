import java.math.BigDecimal;
import java.math.RoundingMode;

public final class NumericDemo {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectOverflow(Runnable operation, String message) {
        try {
            operation.run();
        } catch (ArithmeticException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    public static void main(String[] args) {
        double binarySum = 0.1 + 0.2;
        check(binarySum != 0.3, "浮点求和应保留近似误差");
        BigDecimal tenth = new BigDecimal("0.1");
        check(new BigDecimal(0.1).compareTo(tenth) != 0, "double 构造器保留二进制近似值");
        check(BigDecimal.valueOf(0.1).equals(tenth), "valueOf 使用 double 的十进制字符串表示");
        BigDecimal sum = tenth.add(new BigDecimal("0.2"));
        check(sum.compareTo(new BigDecimal("0.3")) == 0, "十进制求和错误");
        check(BigDecimal.valueOf(binarySum).compareTo(sum) != 0, "valueOf 不能恢复已丢失的精度");

        check(!new BigDecimal("1.0").equals(new BigDecimal("1.00")), "equals 应考虑 scale");
        check(new BigDecimal("1.0").compareTo(new BigDecimal("1.00")) == 0, "数值应相同");
        check(new BigDecimal("1.005").setScale(2, RoundingMode.HALF_UP)
                .equals(new BigDecimal("1.01")), "舍入错误");
        expectOverflow(() -> Math.addExact(Integer.MAX_VALUE, 1), "应检测到 int 加法溢出");
        expectOverflow(() -> Math.multiplyExact(Long.MAX_VALUE, 2L), "应检测到 long 乘法溢出");
        System.out.println("PASS NumericDemo: binary vs decimal, construction, scale, rounding, add/multiply overflow");
    }
}
