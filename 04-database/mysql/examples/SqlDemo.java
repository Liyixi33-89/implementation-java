import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SqlDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record User(long id, String username) {}
    record Order(long id, long userId, String orderNo, String requestId, BigDecimal amount) {}

    static final class MiniDb {
        final Map<Long, User> users = new LinkedHashMap<>();
        final Map<Long, Order> orders = new LinkedHashMap<>();
        final Map<String, Long> usernameIndex = new LinkedHashMap<>();
        final Map<String, Long> orderNoIndex = new LinkedHashMap<>();
        final Map<String, Long> requestIndex = new LinkedHashMap<>();
        long userSeq;
        long orderSeq;

        User insertUser(String username) {
            if (username == null || username.isBlank()) throw new IllegalArgumentException("username required");
            if (usernameIndex.containsKey(username)) throw new IllegalStateException("duplicate username: " + username);
            User user = new User(++userSeq, username);
            users.put(user.id(), user);
            usernameIndex.put(username, user.id());
            return user;
        }

        Order insertOrder(long userId, String orderNo, String requestId, BigDecimal amount) {
            if (!users.containsKey(userId)) throw new IllegalArgumentException("FK violation: user " + userId);
            if (orderNoIndex.containsKey(orderNo)) throw new IllegalStateException("duplicate order_no: " + orderNo);
            String key = userId + ":" + requestId;
            if (requestIndex.containsKey(key)) throw new IllegalStateException("duplicate request_id for user");
            if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("amount must be >= 0");
            Order order = new Order(++orderSeq, userId, orderNo, requestId, amount);
            orders.put(order.id(), order);
            orderNoIndex.put(orderNo, order.id());
            requestIndex.put(key, order.id());
            return order;
        }

        /** 等价于 JOIN orders ON user_id = users.id WHERE username = ? ORDER BY id */
        List<Order> ordersOf(String username) {
            Long userId = usernameIndex.get(username);
            if (userId == null) return List.of();
            List<Order> result = new ArrayList<>();
            for (Order order : orders.values()) {
                if (order.userId() == userId) result.add(order);
            }
            return result;
        }

        /** 稳定分页：按 id 升序，page 从 1 开始，size 上限 100。 */
        List<Order> page(String username, int page, int size) {
            if (page < 1 || size < 1 || size > 100) throw new IllegalArgumentException("page/size out of range");
            List<Order> all = ordersOf(username);
            int from = Math.min(all.size(), (page - 1) * size);
            int to = Math.min(all.size(), from + size);
            return all.subList(from, to);
        }

        BigDecimal sumAmount(String username) {
            BigDecimal total = BigDecimal.ZERO;
            for (Order order : ordersOf(username)) total = total.add(order.amount());
            return total;
        }
    }

    public static void main(String[] args) {
        MiniDb db = new MiniDb();
        User alice = db.insertUser("alice");
        User bob = db.insertUser("bob");
        db.insertOrder(alice.id(), "O1", "r1", new BigDecimal("10.50"));
        db.insertOrder(alice.id(), "O2", "r2", new BigDecimal("20.00"));
        db.insertOrder(bob.id(), "O3", "r1", new BigDecimal("5.00"));

        // 主键/唯一约束：重复 username 被拒绝
        boolean duplicate = false;
        try { db.insertUser("alice"); } catch (IllegalStateException expected) { duplicate = true; }
        check(duplicate, "唯一用户名应被拒绝");

        // 外键：不存在的用户不能下单
        boolean fk = false;
        try { db.insertOrder(9999, "O9", "r9", BigDecimal.ONE); } catch (IllegalArgumentException expected) { fk = true; }
        check(fk, "外键约束应拒绝不存在的用户");

        // 唯一约束 (user_id, request_id)：同用户同 requestId 重复被拒；不同用户同 requestId 允许
        boolean req = false;
        try { db.insertOrder(alice.id(), "O4", "r1", BigDecimal.ONE); } catch (IllegalStateException expected) { req = true; }
        check(req, "同用户重复 request_id 应被拒绝");
        check(db.ordersOf("bob").size() == 1, "不同用户可共用同一 request_id");

        // JOIN 结果与聚合
        check(db.ordersOf("alice").size() == 2, "alice 应有 2 单");
        check(db.sumAmount("alice").compareTo(new BigDecimal("30.50")) == 0, "alice 汇总错误");
        check(db.ordersOf("nobody").isEmpty(), "不存在的用户应返回空");

        // 分页：稳定顺序 + 边界
        check(db.page("alice", 1, 1).get(0).orderNo().equals("O1"), "第一页错误");
        check(db.page("alice", 2, 1).get(0).orderNo().equals("O2"), "第二页错误");
        check(db.page("alice", 3, 1).isEmpty(), "超出页应返回空");
        boolean badPage = false;
        try { db.page("alice", 1, 101); } catch (IllegalArgumentException expected) { badPage = true; }
        check(badPage, "size 超过上限应被拒绝");

        System.out.println("PASS SqlDemo: PK/unique/FK constraints, join, aggregate, stable pagination");
    }
}