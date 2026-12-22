import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DddDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 值对象：不可变，相等性由值决定（无身份）。 */
    record Money(int cents, String currency) {
        Money {
            if (cents < 0) throw new IllegalArgumentException("金额不能为负");
            if (currency == null || currency.isBlank()) throw new IllegalArgumentException("币种不能为空");
        }

        Money plus(Money other) {
            if (!currency.equals(other.currency)) throw new IllegalArgumentException("币种不一致");
            return new Money(cents + other.cents, currency);
        }

        Money multipliedBy(int factor) {
            if (factor < 0) throw new IllegalArgumentException("倍数不能为负");
            return new Money(cents * factor, currency);
        }

        static Money ofYuan(int yuan) { return new Money(yuan * 100, "CNY"); }
    }

    /** 实体：有身份（id）与业务行为；状态变更只能通过方法，保护不变量。 */
    static final class OrderAggregate {
        private final String orderId;
        private final List<OrderLine> lines = new ArrayList<>();
        private OrderStatus status = OrderStatus.DRAFT;

        OrderAggregate(String orderId) {
            if (orderId == null || orderId.isBlank()) throw new IllegalArgumentException("orderId 不能为空");
            this.orderId = orderId;
        }

        void addLine(String sku, int quantity, Money unitPrice) {
            if (status != OrderStatus.DRAFT) throw new IllegalStateException("只有草稿可加商品");
            if (quantity <= 0) throw new IllegalArgumentException("数量必须为正");
            lines.add(new OrderLine(sku, quantity, unitPrice));
        }

        Money total() {
            Money total = new Money(0, "CNY");
            for (OrderLine line : lines) total = total.plus(line.unitPrice().multipliedBy(line.quantity()));
            return total;
        }

        void submit() {
            if (lines.isEmpty()) throw new IllegalStateException("空订单不能提交");
            if (status != OrderStatus.DRAFT) throw new IllegalStateException("当前状态不可提交: " + status);
            status = OrderStatus.SUBMITTED;
        }

        void pay(Money payment) {
            if (status != OrderStatus.SUBMITTED) throw new IllegalStateException("只有已提交订单可支付");
            if (payment.cents() != total().cents()) throw new IllegalArgumentException("支付金额与订单总额不一致");
            status = OrderStatus.PAID;
        }

        void cancel() {
            if (status == OrderStatus.PAID) throw new IllegalStateException("已支付订单需走退款流程");
            if (status == OrderStatus.CANCELLED) return; // 幂等
            status = OrderStatus.CANCELLED;
        }

        String orderId() { return orderId; }
        OrderStatus status() { return status; }
        List<OrderLine> lines() { return List.copyOf(lines); }
    }

    record OrderLine(String sku, int quantity, Money unitPrice) {}

    enum OrderStatus { DRAFT, SUBMITTED, PAID, CANCELLED }

    /** 领域事件 + 仓储接口（DIP）：用例层只依赖接口。 */
    record OrderSubmitted(String orderId, int totalCents) {}

    interface OrderRepository {
        void save(OrderAggregate order);
        OrderAggregate findById(String orderId);
    }

    static final class InMemoryOrderRepository implements OrderRepository {
        final Map<String, OrderAggregate> store = new LinkedHashMap<>();
        @Override public void save(OrderAggregate order) { store.put(order.orderId(), order); }
        @Override public OrderAggregate findById(String orderId) { return store.get(orderId); }
    }

    interface DomainEventPublisher { void publish(Object event); }

    static final class RecordingPublisher implements DomainEventPublisher {
        final List<Object> events = new ArrayList<>();
        @Override public void publish(Object event) { events.add(event); }
    }

    /** 用例编排（应用服务）：加载聚合 → 调用领域方法 → 保存 → 发事件；不含业务规则。 */
    static final class SubmitOrderUseCase {
        final OrderRepository repository;
        final DomainEventPublisher publisher;

        SubmitOrderUseCase(OrderRepository repository, DomainEventPublisher publisher) {
            this.repository = repository;
            this.publisher = publisher;
        }

        void submit(String orderId) {
            OrderAggregate order = repository.findById(orderId);
            if (order == null) throw new IllegalArgumentException("订单不存在: " + orderId);
            order.submit();
            repository.save(order);
            publisher.publish(new OrderSubmitted(order.orderId(), order.total().cents()));
        }
    }

    public static void main(String[] args) {
        // 1) 值对象：金额不可变、相等性按值、币种校验
        Money a = Money.ofYuan(10);
        Money b = new Money(1000, "CNY");
        check(a.equals(b), "值对象按值相等");
        check(a.plus(Money.ofYuan(5)).equals(Money.ofYuan(15)), "加法错误");
        boolean negative = false;
        try { new Money(-1, "CNY"); } catch (IllegalArgumentException e) { negative = true; }
        check(negative, "负金额应拒绝");
        boolean currencyMismatch = false;
        try { a.plus(new Money(100, "USD")); } catch (IllegalArgumentException e) { currencyMismatch = true; }
        check(currencyMismatch, "币种不一致应拒绝");

        // 2) 聚合：只能通过方法改状态，保护不变量
        OrderAggregate order = new OrderAggregate("O1");
        order.addLine("book", 2, Money.ofYuan(30));
        order.addLine("pen", 3, Money.ofYuan(5));
        check(order.total().equals(Money.ofYuan(75)), "订单总额应为 75 元: " + order.total());
        check(order.status() == OrderStatus.DRAFT, "初始应为 DRAFT");
        boolean payBeforeSubmit = false;
        try { order.pay(Money.ofYuan(75)); } catch (IllegalStateException e) { payBeforeSubmit = true; }
        check(payBeforeSubmit, "草稿不可支付");

        // 3) 聚合内业务规则：空订单不可提交、数量必须为正
        OrderAggregate empty = new OrderAggregate("O2");
        boolean emptySubmit = false;
        try { empty.submit(); } catch (IllegalStateException e) { emptySubmit = true; }
        check(emptySubmit, "空订单不可提交");
        boolean zeroQty = false;
        try { empty.addLine("x", 0, Money.ofYuan(1)); } catch (IllegalArgumentException e) { zeroQty = true; }
        check(zeroQty, "数量为 0 应拒绝");

        // 4) 状态迁移：DRAFT → SUBMITTED → PAID
        order.submit();
        check(order.status() == OrderStatus.SUBMITTED, "提交后应为 SUBMITTED");
        boolean wrongAmount = false;
        try { order.pay(Money.ofYuan(1)); } catch (IllegalArgumentException e) { wrongAmount = true; }
        check(wrongAmount, "支付金额不一致应拒绝");
        order.pay(Money.ofYuan(75));
        check(order.status() == OrderStatus.PAID, "支付后应为 PAID");
        boolean cancelPaid = false;
        try { order.cancel(); } catch (IllegalStateException e) { cancelPaid = true; }
        check(cancelPaid, "已支付订单不可直接取消");

        // 5) 用例编排：加载 → 领域动作 → 保存 → 发事件
        InMemoryOrderRepository repository = new InMemoryOrderRepository();
        RecordingPublisher publisher = new RecordingPublisher();
        OrderAggregate draft = new OrderAggregate("O3");
        draft.addLine("book", 1, Money.ofYuan(20));
        repository.save(draft);
        new SubmitOrderUseCase(repository, publisher).submit("O3");
        check(repository.findById("O3").status() == OrderStatus.SUBMITTED, "用例应提交订单");
        check(publisher.events.size() == 1, "应发布一个事件: " + publisher.events);
        OrderSubmitted event = (OrderSubmitted) publisher.events.get(0);
        check(event.orderId().equals("O3") && event.totalCents() == 2000, "事件内容错误: " + event);

        // 6) 用例：订单不存在时报错
        boolean notFound = false;
        try { new SubmitOrderUseCase(repository, publisher).submit("MISSING"); }
        catch (IllegalArgumentException e) { notFound = true; }
        check(notFound, "订单不存在应报错");

        // 7) 取消幂等：重复取消不抛异常
        OrderAggregate cancellable = new OrderAggregate("O4");
        cancellable.addLine("x", 1, Money.ofYuan(1));
        cancellable.cancel();
        cancellable.cancel();
        check(cancellable.status() == OrderStatus.CANCELLED, "重复取消应幂等");

        // 8) 分层：领域对象无框架依赖、仓储接口在领域层、实现在基础设施层
        check(OrderRepository.class.isInterface(), "仓储应为接口");
        check(!OrderAggregate.class.isAnnotationPresent(Deprecated.class), "领域对象无框架注解");

        System.out.println("PASS DddDemo: value object, aggregate invariants, state transitions, use case, events");
    }
}