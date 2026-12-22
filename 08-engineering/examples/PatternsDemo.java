import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class PatternsDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 策略模式：同一接口多种算法，调用方按上下文选择，新增算法不改调用方。 */
    interface ShippingStrategy {
        String name();
        int costCents(int weightGrams);
    }

    static final class StandardShipping implements ShippingStrategy {
        @Override public String name() { return "standard"; }
        @Override public int costCents(int weightGrams) { return 500 + weightGrams / 10; }
    }

    static final class ExpressShipping implements ShippingStrategy {
        @Override public String name() { return "express"; }
        @Override public int costCents(int weightGrams) { return 1000 + weightGrams / 5; }
    }

    static final class FreeShipping implements ShippingStrategy {
        @Override public String name() { return "free"; }
        @Override public int costCents(int weightGrams) { return 0; }
    }

    static final class ShippingCalculator {
        int total(int weightGrams, ShippingStrategy strategy) {
            if (weightGrams <= 0) throw new IllegalArgumentException("weight must be positive");
            return strategy.costCents(weightGrams);
        }
    }

    /** 工厂模式：按类型创建实现，调用方不需要知道具体类名。 */
    enum PaymentType { ALIPAY, WECHAT, CARD }

    interface PaymentMethod {
        String payCents(int cents);
    }

    static final class Alipay implements PaymentMethod {
        @Override public String payCents(int cents) { return "alipay:" + cents; }
    }

    static final class WechatPay implements PaymentMethod {
        @Override public String payCents(int cents) { return "wechat:" + cents; }
    }

    static final class CardPay implements PaymentMethod {
        @Override public String payCents(int cents) { return "card:" + cents; }
    }

    static final class PaymentFactory {
        private final Map<PaymentType, PaymentMethod> methods = new EnumMap<>(PaymentType.class);

        PaymentFactory() {
            methods.put(PaymentType.ALIPAY, new Alipay());
            methods.put(PaymentType.WECHAT, new WechatPay());
            methods.put(PaymentType.CARD, new CardPay());
        }

        PaymentMethod create(PaymentType type) {
            PaymentMethod method = methods.get(type);
            if (method == null) throw new IllegalArgumentException("unsupported payment type: " + type);
            return method;
        }
    }

    /** 状态机：订单状态与允许的迁移显式声明；非法迁移抛异常。 */
    enum OrderState { CREATED, PAYING, PAID, SHIPPED, COMPLETED, CANCELLED, REFUNDED }

    enum OrderEvent { PAY, PAY_SUCCESS, PAY_FAIL, SHIP, DELIVER, CANCEL, REFUND }

    static final class OrderStateMachine {
        private final Map<OrderState, Map<OrderEvent, OrderState>> transitions = new HashMap<>();
        OrderState state = OrderState.CREATED;

        OrderStateMachine add(OrderState from, OrderEvent event, OrderState to) {
            transitions.computeIfAbsent(from, k -> new EnumMap<>(OrderEvent.class)).put(event, to);
            return this;
        }

        OrderState fire(OrderEvent event) {
            OrderState next = transitions.getOrDefault(state, Map.of()).get(event);
            if (next == null) throw new IllegalStateException("illegal transition: " + state + " --" + event + "--> ?");
            state = next;
            return state;
        }
    }

    /** 状态机：合法路径 */
    static OrderStateMachine orderStateMachine() {
        return new OrderStateMachine()
                .add(OrderState.CREATED, OrderEvent.PAY, OrderState.PAYING)
                .add(OrderState.CREATED, OrderEvent.CANCEL, OrderState.CANCELLED)
                .add(OrderState.PAYING, OrderEvent.PAY_SUCCESS, OrderState.PAID)
                .add(OrderState.PAYING, OrderEvent.PAY_FAIL, OrderState.CANCELLED)
                .add(OrderState.PAID, OrderEvent.SHIP, OrderState.SHIPPED)
                .add(OrderState.SHIPPED, OrderEvent.DELIVER, OrderState.COMPLETED)
                .add(OrderState.PAID, OrderEvent.REFUND, OrderState.REFUNDED);
    }

    /** 观察者/事件总线：发布事件通知多个订阅者，互不耦合。 */
    static final class EventBus {
        private final Map<String, List<Function<String, String>>> listeners = new HashMap<>();

        void subscribe(String event, Function<String, String> listener) {
            listeners.computeIfAbsent(event, k -> new ArrayList<>()).add(listener);
        }

        List<String> publish(String event, String payload) {
            List<String> results = new ArrayList<>();
            for (Function<String, String> listener : listeners.getOrDefault(event, List.of())) {
                results.add(listener.apply(payload));
            }
            return results;
        }
    }

    public static void main(String[] args) {
        // 1) 策略模式：同一计算器，不同运费策略
        ShippingCalculator calculator = new ShippingCalculator();
        StandardShipping standard = new StandardShipping();
        ExpressShipping express = new ExpressShipping();
        check(calculator.total(1000, standard) == 600, "标准运费错误: " + calculator.total(1000, standard));
        check(calculator.total(1000, express) == 1200, "快递运费错误: " + calculator.total(1000, express));
        check(calculator.total(1000, new FreeShipping()) == 0, "免运费错误");
        check(express.costCents(1000) > standard.costCents(1000), "快递应比标准贵");
        boolean invalidWeight = false;
        try { calculator.total(0, standard); } catch (IllegalArgumentException e) { invalidWeight = true; }
        check(invalidWeight, "重量非法应拒绝");

        // 2) 工厂模式：按枚举创建支付方式
        PaymentFactory factory = new PaymentFactory();
        check(factory.create(PaymentType.ALIPAY).payCents(100).equals("alipay:100"), "支付宝支付错误");
        check(factory.create(PaymentType.WECHAT).payCents(200).equals("wechat:200"), "微信支付错误");
        check(factory.create(PaymentType.CARD).payCents(300).equals("card:300"), "银行卡支付错误");
        check(factory.create(PaymentType.ALIPAY) != factory.create(PaymentType.WECHAT), "不同类型应不同实现");
        boolean unsupported = false;
        try { factory.create(null); } catch (IllegalArgumentException e) { unsupported = true; }
        check(unsupported, "未知支付类型应抛异常");

        // 3) 状态机：合法迁移路径
        OrderStateMachine machine = orderStateMachine();
        check(machine.fire(OrderEvent.PAY) == OrderState.PAYING, "CREATED→PAYING 错误");
        check(machine.fire(OrderEvent.PAY_SUCCESS) == OrderState.PAID, "PAYING→PAID 错误");
        check(machine.fire(OrderEvent.SHIP) == OrderState.SHIPPED, "PAID→SHIPPED 错误");
        check(machine.fire(OrderEvent.DELIVER) == OrderState.COMPLETED, "SHIPPED→COMPLETED 错误");

        // 4) 状态机：非法迁移被拒绝（完成订单不能再支付）
        boolean illegal = false;
        try { machine.fire(OrderEvent.PAY); } catch (IllegalStateException e) { illegal = true; }
        check(illegal, "非法迁移应抛异常");

        // 5) 状态机：取消与退款分支
        OrderStateMachine m2 = orderStateMachine();
        m2.fire(OrderEvent.PAY);
        check(m2.fire(OrderEvent.PAY_FAIL) == OrderState.CANCELLED, "支付失败应取消");
        boolean cancelledPay = false;
        try { m2.fire(OrderEvent.PAY); } catch (IllegalStateException e) { cancelledPay = true; }
        check(cancelledPay, "已取消订单不可再支付");

        OrderStateMachine m3 = orderStateMachine();
        m3.fire(OrderEvent.PAY); m3.fire(OrderEvent.PAY_SUCCESS);
        check(m3.fire(OrderEvent.REFUND) == OrderState.REFUNDED, "已支付可退款");

        // 6) 事件总线：一个事件通知多个监听器
        EventBus bus = new EventBus();
        bus.subscribe("ORDER_PAID", payload -> "sms:" + payload);
        bus.subscribe("ORDER_PAID", payload -> "points:" + payload);
        List<String> delivered = bus.publish("ORDER_PAID", "o1");
        check(delivered.equals(List.of("sms:o1", "points:o1")), "事件应通知所有监听器: " + delivered);
        check(bus.publish("UNKNOWN", "x").isEmpty(), "无监听器应返回空");

        // 7) 策略 vs 状态：策略由调用方选择，状态由对象内部演化
        check(standard.name().equals("standard") && express.name().equals("express"), "策略名");
        check(machine.state == OrderState.COMPLETED, "状态机终态");

        System.out.println("PASS PatternsDemo: strategy, factory, state machine legal/illegal, event bus");
    }
}