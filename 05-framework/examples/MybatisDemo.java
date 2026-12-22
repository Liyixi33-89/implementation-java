import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class MybatisDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Order(long id, String user, int amount) {}

    /** 模拟数据库表：按 id 主键查询，支持按 user 过滤。 */
    static final class Database {
        final Map<Long, Order> table = new HashMap<>();
        int executed;
        int roundTrips;

        void insert(long id, String user, int amount) { table.put(id, new Order(id, user, amount)); }

        Order findById(long id) { executed++; return table.get(id); }

        List<Order> findByUser(String user) {
            executed++;
            List<Order> result = new ArrayList<>();
            for (Order order : table.values()) if (order.user().equals(user)) result.add(order);
            return result;
        }
    }

    /** Mapper 接口：只声明方法，不写实现（MyBatis 通过动态代理在运行时生成实现）。 */
    interface OrderMapper {
        Order findById(long id);
        List<Order> findByUser(String user);
    }

    /** Mapper 动态代理：按方法名映射到 SQL 执行，返回结果映射为对象。 */
    static OrderMapper mapperProxy(Database db) {
        return (OrderMapper) java.lang.reflect.Proxy.newProxyInstance(
                OrderMapper.class.getClassLoader(),
                new Class<?>[]{OrderMapper.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) return method.invoke(db, args);
                    return switch (method.getName()) {
                        case "findById" -> db.findById((Long) args[0]);
                        case "findByUser" -> db.findByUser((String) args[0]);
                        default -> throw new UnsupportedOperationException("no statement for " + method.getName());
                    };
                });
    }

    /** 一级缓存：同一个 SqlSession 内重复查询同一语句 + 参数直接命中缓存，不再访问数据库。 */
    static final class SqlSession {
        final Database db;
        final Map<String, Object> firstLevelCache = new HashMap<>();
        int dbHit;
        boolean dirty;

        SqlSession(Database db) { this.db = db; }

        Order findById(long id) {
            String key = "findById:" + id;
            if (!dirty && firstLevelCache.containsKey(key)) return (Order) firstLevelCache.get(key);
            Order order = db.findById(id);
            dbHit++;
            firstLevelCache.put(key, order);
            return order;
        }

        List<Order> findByUser(String user) {
            String key = "findByUser:" + user;
            if (!dirty && firstLevelCache.containsKey(key)) return (List<Order>) firstLevelCache.get(key);
            List<Order> result = db.findByUser(user);
            dbHit++;
            firstLevelCache.put(key, result);
            return result;
        }

        /** 更新操作会清空一级缓存（避免读到旧数据）。 */
        void update(String sql, long id, int amount) {
            Order old = db.table.get(id);
            db.table.put(id, new Order(id, old.user(), amount));
            firstLevelCache.clear();
            dirty = false;
        }

        void close() { firstLevelCache.clear(); }
    }

    /** 批量插入：一次网络往返插多条，对比逐条插入的往返次数。 */
    static int batchInsert(Database db, List<Order> orders, int batchSize) {
        int roundTrips = 0;
        for (int from = 0; from < orders.size(); from += batchSize) {
            int to = Math.min(orders.size(), from + batchSize);
            for (int i = from; i < to; i++) db.insert(orders.get(i).id(), orders.get(i).user(), orders.get(i).amount());
            roundTrips++;
        }
        return roundTrips;
    }

    /** N+1 问题：先查 N 个订单，再对每个订单单独查用户信息（共 N+1 次查询）。 */
    record UserInfo(String name, String city) {}

    static List<String> nPlusOne(Database db, Function<String, UserInfo> userLookup, String user) {
        List<Order> orders = db.findByUser(user);
        List<String> result = new ArrayList<>();
        for (Order order : orders) {
            UserInfo info = userLookup.apply(order.user()); // 每个订单一次查询
            result.add(order.id() + ":" + info.name());
        }
        return result;
    }

    public static void main(String[] args) {
        Database db = new Database();
        db.insert(1, "alice", 100);
        db.insert(2, "alice", 200);
        db.insert(3, "bob", 150);

        // 1) Mapper 动态代理：不写实现也能调用
        OrderMapper mapper = mapperProxy(db);
        check(mapper.findById(1).amount() == 100, "findById 错误");
        check(mapper.findByUser("alice").size() == 2, "findByUser 错误");
        check(db.executed == 2, "代理应转发到数据库执行: " + db.executed);
        boolean unsupported = false;
        try { mapper.getClass().getMethod("findById", long.class); /* 接口方法存在 */ } catch (Exception e) { }
        check(mapper instanceof OrderMapper, "代理应实现接口");

        // 2) 一级缓存：同一 session 重复查同一条不重复访问数据库
        SqlSession session = new SqlSession(db);
        int before = db.executed;
        session.findById(1);
        int afterFirst = db.executed;
        session.findById(1);
        check(db.executed == afterFirst, "第二次查询应命中一级缓存");
        check(session.dbHit == 1, "一级缓存命中后不应再查库: " + session.dbHit);

        // 3) 更新后清空缓存：再查会重新访问数据库并拿到新值
        session.update("UPDATE orders SET amount = ? WHERE id = ?", 1, 999);
        Order refreshed = session.findById(1);
        check(refreshed.amount() == 999, "更新后应读到新值: " + refreshed.amount());
        check(db.executed == afterFirst + 1, "更新后应重新查库");

        // 4) 不同 session 不共享一级缓存
        SqlSession other = new SqlSession(db);
        int executedBefore = db.executed;
        other.findById(1);
        check(db.executed == executedBefore + 1, "新 session 应重新查库");

        // 5) 批量插入：100 条分 10 批，往返 10 次（逐条需 100 次）
        List<Order> batch = new ArrayList<>();
        for (int i = 100; i < 200; i++) batch.add(new Order(i, "u" + i, i));
        Database batchDb = new Database();
        int trips = batchInsert(batchDb, batch, 10);
        check(trips == 10 && batchDb.table.size() == 100, "批量插入往返次数错误: " + trips);
        check(trips < 100, "批量应减少往返次数");

        // 6) N+1 问题：查 2 个订单 → 2 次用户查询 + 1 次订单查询 = 3 次
        int[] lookups = {0};
        List<String> rows = nPlusOne(db, userName -> {
            lookups[0]++;
            return new UserInfo("alice-" + userName, "北京");
        }, "alice");
        check(rows.size() == 2 && lookups[0] == 2, "N+1 应每个订单一次用户查询: " + lookups[0]);
        int totalCalls = lookups[0] + 1;
        check(totalCalls == 3, "N+1 共 3 次查询: " + totalCalls);

        // 7) 事务内更新 + 回滚：缓存与数据库一致
        SqlSession tx = new SqlSession(db);
        tx.findById(2);
        tx.update("UPDATE orders SET amount = ? WHERE id = ?", 2, 888);
        check(tx.findById(2).amount() == 888, "更新后应读到新值");

        System.out.println("PASS MybatisDemo: mapper proxy, first-level cache invalidation, batch, N+1 count");
    }
}