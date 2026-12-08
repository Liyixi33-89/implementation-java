import java.math.BigDecimal;
import java.math.RoundingMode;

public final class NumericDemo {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        BigDecimal sum = new BigDecimal("0.1").add(new BigDecimal("0.2"));
        check(sum.compareTo(new BigDecimal("0.3")) == 0, "十进制求和错误");
        check(!new BigDecimal("1.0").equals(new BigDecimal("1.00")), "equals 应考虑 scale");
        check(new BigDecimal("1.0").compareTo(new BigDecimal("1.00")) == 0, "数值应相同");
        check(new BigDecimal("1.005").setScale(2, RoundingMode.HALF_UP)
                .equals(new BigDecimal("1.01")), "舍入错误");
        boolean overflow = false;
        try { Math.addExact(Integer.MAX_VALUE, 1); }
        catch (ArithmeticException expected) { overflow = true; }
        check(overflow, "应检测到溢出");
        System.out.println("PASS NumericDemo: decimal, scale, rounding, overflow");
    }
}
