import java.util.HashMap;
import java.util.Map;

public final class IntegrationTestDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟 Testcontainers 生命周期：一次性启动，所有测试共享，测试结束关闭。 */
    static class Container {
        final String name;
        boolean running;
        int starts;
        Container(String name) { this.name = name; }
        void start() { if (!running) { running = true; starts++; } }
        void stop() { running = false; }
    }

    static final class PostgresContainer extends Container {
        final Map<String, String> env = new HashMap<>();
        PostgresContainer() { super("postgres:17"); }
        PostgresContainer withEnv(String key, String value) { env.put(key, value); return this; }
    }

    /** 模拟数据库连接与事务回滚：集成测试应跑在真实数据库上，但每个测试后清理数据。 */
    static final class RealDb {
        final Map<Integer, String> rows = new HashMap<>();

        void insert(int id, String value) { rows.put(id, value); }
        String find(int id) { return rows.get(id); }
        int count() { return rows.size(); }
    }

    /** 集成测试场景：启动真实依赖 → 建表/迁移 → 执行用例 → 回滚/清理。 */
    static final class Suite {
        final PostgresContainer container = new PostgresContainer();
        final RealDb db = new RealDb();
        int passed;
        int failed;

        void setUp() {
            container.start();
            // 模拟 Flyway 迁移：创建表结构（这里用空表表示）
        }

        void tearDown() {
            db.rows.clear();
            container.stop();
        }

        void test(String name, Runnable body) {
            // 每个测试前清空数据，保证相互独立
            db.rows.clear();
            try {
                body.run();
                passed++;
            } catch (Throwable failure) {
                failed++;
                System.err.println("FAIL " + name + ": " + failure.getMessage());
            }
        }
    }

    /** 事务回滚测试：测试方法内写入的数据在回滚后不可见。 */
    static String runInRollback(RealDb db, int id, String value) {
        db.insert(id, value);
        String duringTransaction = db.find(id);
        db.rows.remove(id); // 模拟回滚
        return duringTransaction;
    }

    public static void main(String[] args) {
        // 1) Testcontainers 生命周期：启动一次，所有测试共享
        PostgresContainer container = new PostgresContainer().withEnv("POSTGRES_DB", "test");
        container.start();
        container.start(); // 重复启动幂等
        check(container.running && container.starts == 1, "容器应只启动一次: " + container.starts);
        check("test".equals(container.env.get("POSTGRES_DB")), "容器环境变量错误");
        container.stop();
        check(!container.running, "停止后应不在运行");

        // 2) 集成测试套件：测试间隔离 + 真实依赖
        Suite suite = new Suite();
        suite.setUp();
        check(suite.container.running, "套件应启动容器");
        suite.test("insert and find", () -> {
            suite.db.insert(1, "alice");
            check("alice".equals(suite.db.find(1)), "应读到插入数据");
        });
        suite.test("second test sees clean db", () -> {
            check(suite.db.count() == 0, "第二个测试不应看到上一个测试的数据: " + suite.db.count());
        });
        suite.tearDown();
        check(!suite.container.running && suite.db.count() == 0, "tearDown 应停容器并清数据");
        check(suite.passed == 2 && suite.failed == 0, "全部测试应通过: p=" + suite.passed + " f=" + suite.failed);

        // 3) 事务回滚：事务内可见，回滚后不可见
        RealDb db = new RealDb();
        String during = runInRollback(db, 10, "x");
        check("x".equals(during), "事务内应可见");
        check(db.find(10) == null, "回滚后不应可见");

        // 4) 失败测试被记录且不污染后续
        Suite failureSuite = new Suite();
        failureSuite.setUp();
        failureSuite.test("failing", () -> { throw new AssertionError("expected failure"); });
        failureSuite.test("still runs", () -> check(failureSuite.db.count() == 0, "后续测试应仍可运行"));
        failureSuite.tearDown();
        check(failureSuite.failed == 1 && failureSuite.passed == 1,
                "失败应被记录且不影响后续: p=" + failureSuite.passed + " f=" + failureSuite.failed);

        // 5) 迁移幂等：重复执行迁移不重复建表（简化：同一 key 覆盖）
        Map<String, String> schema = new HashMap<>();
        schema.put("V1__orders", "CREATE TABLE orders(...)");
        schema.put("V1__orders", "CREATE TABLE orders(...)");
        check(schema.size() == 1, "迁移登记应幂等");

        System.out.println("PASS IntegrationTestDemo: container lifecycle, isolation, rollback, failure recorded, migration idempotent");
    }
}