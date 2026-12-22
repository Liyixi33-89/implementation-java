import java.util.ArrayList;
import java.util.List;

public final class SolidDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 订单领域对象：只承载业务规则（SRP：单一职责）。 */
    static final class Order {
        final String id;
        final int quantity;
        final int unitPriceCents;
        boolean paid;
        boolean cancelled;

        Order(String id, int quantity, int unitPriceCents) {
            this.id = id;
            this.quantity = quantity;
            this.unitPriceCents = unitPriceCents;
        }

        int totalCents() { return quantity * unitPriceCents; }

        void pay() { paid = true; }
        void cancel() { cancelled = true; }
        boolean canCancel() { return !paid && !cancelled; }
    }

    /** 违反 SRP 的反例：一个类同时管订单、持久化、通知、打印。 */
    static final class GodOrderService {
        final List<String> sideEffects = new ArrayList<>();

        String placeOrder(String id, int qty) {
            sideEffects.add("db:insert:" + id);       // 持久化
            sideEffects.add("mail:send:" + id);       // 通知
            sideEffects.add("log:" + id);             // 日志
            return "O" + id + "-" + qty;
        }
    }

    /** 拆分后：每个类只做一件事，通过接口组合。 */
    interface OrderRepository { void save(String id); }

    interface Notifier { void notify(String id); }

    interface Clock { long nowMs(); }

    static final class InMemoryOrderRepository implements OrderRepository {
        final List<String> saved = new ArrayList<>();
        @Override public void save(String id) { saved.add(id); }
    }

    static final class LogNotifier implements Notifier {
        final List<String> sent = new ArrayList<>();
        @Override public void notify(String id) { sent.add(id); }
    }

    static final class FixedClock implements Clock {
        final long now;
        FixedClock(long now) { this.now = now; }
        @Override public long nowMs() { return now; }
    }

    /** 用例服务：依赖抽象（DIP），不依赖具体实现；测试时可注入内存实现与固定时钟。 */
    static final class PlaceOrderService {
        final OrderRepository repository;
        final Notifier notifier;
        final Clock clock;

        PlaceOrderService(OrderRepository repository, Notifier notifier, Clock clock) {
            this.repository = repository;
            this.notifier = notifier;
            this.clock = clock;
        }

        Order place(String id, int quantity, int unitPriceCents) {
            if (quantity <= 0) throw new IllegalArgumentException("quantity must be positive");
            Order order = new Order(id, quantity, unitPriceCents);
            repository.save(order.id);
            notifier.notify(order.id);
            return order;
        }
    }

    /** LSP 反例：子类改变父类行为（不能替代）。 */
    static class Rectangle {
        int width;
        int height;
        void setWidth(int w) { width = w; }
        void setHeight(int h) { height = h; }
        int area() { return width * height; }
    }

    static final class Square extends Rectangle {
        @Override void setWidth(int w) { width = w; height = w; }   // 违反 LSP
        @Override void setHeight(int h) { width = h; height = h; }
    }

    /** LSP 正解：不可变值对象 + 统一接口，用不同实现而不是继承改变行为。 */
    interface Shape { int area(); }

    record Rect(int width, int height) implements Shape {
        @Override public int area() { return width * height; }
    }

    record SquareShape(int side) implements Shape {
        @Override public int area() { return side * side; }
    }

    /** OCP：新增行为靠新增实现，而不是改已有 if/else。 */
    interface DiscountPolicy { int discountCents(int totalCents); }

    static final class NoDiscount implements DiscountPolicy {
        @Override public int discountCents(int totalCents) { return 0; }
    }

    static final class PercentDiscount implements DiscountPolicy {
        final int percent;
        PercentDiscount(int percent) { this.percent = percent; }
        @Override public int discountCents(int totalCents) { return totalCents * percent / 100; }
    }

    static final class ThresholdDiscount implements DiscountPolicy {
        final int thresholdCents;
        final int amountCents;
        ThresholdDiscount(int thresholdCents, int amountCents) {
            this.thresholdCents = thresholdCents;
            this.amountCents = amountCents;
        }
        @Override public int discountCents(int totalCents) {
            return totalCents >= thresholdCents ? amountCents : 0;
        }
    }

    /** ISP：客户端只依赖自己需要的方法，拆成小接口。 */
    interface Payer { void pay(Order order); }

    interface Refunder { void refund(Order order); }

    static final class OrderPayment implements Payer {
        @Override public void pay(Order order) { order.pay(); }
    }

    static final class OrderRefund implements Refunder {
        @Override public void refund(Order order) { order.cancel(); }
    }

    public static void main(String[] args) {
        // 1) SRP：反例把所有副作用塞进一个类
        GodOrderService god = new GodOrderService();
        god.placeOrder("1", 2);
        check(god.sideEffects.size() == 3, "反例应有三类副作用: " + god.sideEffects);

        // 2) SRP + DIP：服务只依赖接口，测试时可替换实现
        InMemoryOrderRepository repository = new InMemoryOrderRepository();
        LogNotifier notifier = new LogNotifier();
        PlaceOrderService service = new PlaceOrderService(repository, notifier, new FixedClock(1000));
        Order order = service.place("o1", 3, 500);
        check(order.totalCents() == 1500, "订单金额错误: " + order.totalCents());
        check(repository.saved.equals(List.of("o1")), "应保存一次: " + repository.saved);
        check(notifier.sent.equals(List.of("o1")), "应通知一次: " + notifier.sent);
        check(service.clock.nowMs() == 1000, "固定时钟应可替换（可测试性）");

        // 3) 非法参数：在领域层拒绝
        boolean rejected = false;
        try { service.place("o2", 0, 500); } catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "数量 <= 0 应拒绝");

        // 4) LSP 反例：用 Square 替代 Rectangle 期望的行为被破坏
        Rectangle rectangle = new Square();
        rectangle.setWidth(5);
        rectangle.setHeight(3);
        check(rectangle.area() == 9, "Square 破坏了 Rectangle 的不变量（area 应为 15 但得到 " + rectangle.area() + "）");

        // 5) LSP 正解：统一 Shape 接口，每种形状独立实现
        List<Shape> shapes = List.of(new Rect(5, 3), new SquareShape(4));
        int totalArea = shapes.stream().mapToInt(Shape::area).sum();
        check(totalArea == 15 + 16, "统一接口面积求和错误: " + totalArea);

        // 6) OCP：新增优惠策略无需修改 PlaceOrderService / 既有策略
        List<DiscountPolicy> policies = List.of(new NoDiscount(), new PercentDiscount(10),
                new ThresholdDiscount(1000, 200));
        Order o3 = new Order("o3", 2, 600); // 1200 分
        int[] discounts = policies.stream().mapToInt(p -> p.discountCents(o3.totalCents())).toArray();
        check(discounts[0] == 0 && discounts[1] == 120 && discounts[2] == 200, "折扣计算错误: " + java.util.Arrays.toString(discounts));

        // 7) ISP：分离支付与退款接口，类只实现自己需要的
        Order o4 = new Order("o4", 1, 100);
        Payer payer = new OrderPayment();
        payer.pay(o4);
        check(o4.paid, "支付后 paid 应为 true");
        Refunder refunder = new OrderRefund();
        refunder.refund(o4);
        check(o4.cancelled, "退款后 cancelled 应为 true");
        check(!o4.canCancel(), "已取消订单不可再取消");

        // 8) 依赖倒置：高层不依赖低层具体类；替换实现行为可验证
        OrderRepository spy = id -> { /* 记录型实现 */ };
        PlaceOrderService another = new PlaceOrderService(spy, new LogNotifier(), new FixedClock(2000));
        check(another.place("o5", 1, 100).id.equals("o5"), "替换实现后功能应正常");

        // 9) 职责边界：领域对象不依赖框架（无 Spring 注解、无数据库）
        check(Order.class.getDeclaredFields().length == 5, "领域对象字段数应符合预期");

        System.out.println("PASS SolidDemo: SRP split, DIP injectable, LSP square trap, OCP policy, ISP split interfaces");
    }
}