import java.math.BigDecimal;

public final class OopDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    interface PaymentChannel {
        String name();
        BigDecimal fee(BigDecimal amount);
    }

    static final class AlipayChannel implements PaymentChannel {
        @Override public String name() { return "ALIPAY"; }
        @Override public BigDecimal fee(BigDecimal amount) {
            if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("金额非法");
            return amount.multiply(new BigDecimal("0.006")).setScale(2, java.math.RoundingMode.HALF_UP);
        }
    }

    static final class MockChannel implements PaymentChannel {
        @Override public String name() { return "MOCK"; }
        @Override public BigDecimal fee(BigDecimal amount) {
            if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("金额非法");
            return BigDecimal.ZERO;
        }
    }

    /** 业务编排只依赖接口；新增渠道不需要修改这里。 */
    static final class Checkout {
        private final PaymentChannel channel;
        Checkout(PaymentChannel channel) { this.channel = channel; }
        BigDecimal pay(BigDecimal amount) {
            if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("支付金额必须大于 0");
            return amount.add(channel.fee(amount));
        }
    }

    static abstract class Notification {
        final String to;
        Notification(String to) { this.to = to; }
        abstract String render(String message);
        final String send(String message) { return "[" + render(message) + "] -> " + to; } // 模板方法：子类只填格式
    }

    static final class SmsNotification extends Notification {
        SmsNotification(String to) { super(to); }
        @Override String render(String message) { return "SMS:" + message; }
    }

    public static void main(String[] args) {
        Checkout alipay = new Checkout(new AlipayChannel());
        Checkout mock = new Checkout(new MockChannel());
        BigDecimal amount = new BigDecimal("100.00");
        check(alipay.pay(amount).compareTo(new BigDecimal("100.60")) == 0, "手续费计算错误");
        check(mock.pay(amount).compareTo(amount) == 0, "多态替换错误");
        boolean rejected = false;
        try { mock.pay(BigDecimal.ZERO); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "零金额应被拒绝");
        check("[SMS:ok] -> 138".equals(new SmsNotification("138").send("ok")), "模板方法错误");
        System.out.println("PASS OopDemo: interface seam, polymorphism, template method");
    }
}