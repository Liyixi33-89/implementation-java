public final class OrderLifecycleDemo {
    enum Status { WAIT_PAY, PAID, CANCELLED }
    static final class Order {
        final int quantity;
        Status status = Status.WAIT_PAY;
        Order(int quantity) { this.quantity = quantity; }
    }
    static final class Store {
        int available = 10;
        int locked;
        int sold;
        synchronized Order create(int quantity) {
            if (quantity <= 0 || quantity > available) throw new IllegalArgumentException("库存不足或数量非法");
            available -= quantity;
            locked += quantity;
            return new Order(quantity);
        }
        synchronized boolean pay(Order order) {
            if (order.status != Status.WAIT_PAY) return false;
            order.status = Status.PAID;
            locked -= order.quantity;
            sold += order.quantity;
            return true;
        }
        synchronized boolean cancel(Order order) {
            if (order.status != Status.WAIT_PAY) return false;
            order.status = Status.CANCELLED;
            locked -= order.quantity;
            available += order.quantity;
            return true;
        }
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Store store = new Store();
        Order paid = store.create(3);
        Order cancelled = store.create(2);
        check(store.pay(paid) && !store.pay(paid), "支付应只生效一次");
        check(!store.cancel(paid), "已支付不能取消");
        check(store.cancel(cancelled) && !store.cancel(cancelled), "取消应只生效一次");
        check(store.available == 7 && store.locked == 0 && store.sold == 3, "库存闭环错误");
        boolean rejected = false;
        try { store.create(8); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected && store.available + store.locked + store.sold == 10, "总量或不足拒绝错误");
        System.out.println("PASS OrderLifecycleDemo: reserve, pay, cancel, invariant");
    }
}
