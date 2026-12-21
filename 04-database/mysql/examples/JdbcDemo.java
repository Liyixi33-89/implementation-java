import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JdbcDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟数据库表：id 自增，name 唯一。 */
    static final class Table {
        final Map<Integer, String> rows = new LinkedHashMap<>();
        private int seq;

        Table copy() {
            Table t = new Table();
            t.rows.putAll(rows);
            t.seq = seq;
            return t;
        }

        void insert(String name) {
            for (String existing : rows.values()) {
                if (existing.equals(name)) throw new IllegalStateException("duplicate name: " + name);
            }
            rows.put(++seq, name);
        }

        int count() { return rows.size(); }
        List<String> names() { return new ArrayList<>(rows.values()); }
    }

    /** 模拟 JDBC Connection：autoCommit=false 时可回滚到上次提交的快照。 */
    static final class FakeConnection implements AutoCloseable {
        Table committed = new Table();
        Table working = committed.copy();
        boolean autoCommit = true;
        boolean closed;

        void setAutoCommit(boolean value) {
            ensureOpen();
            autoCommit = value;
        }

        FakeConnection prepare() {
            ensureOpen();
            return this;
        }

        /** 参数化执行：SQL 文本与参数分离，参数按字面值写入，不做字符串拼接。 */
        int executeUpdate(String sql, Object... params) {
            ensureOpen();
            if (!sql.startsWith("INSERT INTO t(name) VALUES(?)")) {
                throw new IllegalArgumentException("unexpected sql: " + sql);
            }
            if (params.length != 1 || params[0] == null) {
                throw new IllegalArgumentException("expected one parameter");
            }
            working.insert(String.valueOf(params[0]));
            if (autoCommit) committed = working.copy();
            return 1;
        }

        int executeQueryCount(String sql) {
            ensureOpen();
            if (!sql.startsWith("SELECT COUNT(*) FROM t")) throw new IllegalArgumentException("unexpected sql");
            return working.count();
        }

        /** 模拟 SELECT name FROM t 的结果读取（仅用于演示，不对外暴露内部表结构）。 */
        List<String> queryNames() {
            ensureOpen();
            return working.names();
        }

        void commit() {
            ensureOpen();
            if (autoCommit) throw new IllegalStateException("commit in autoCommit mode");
            committed = working.copy();
        }

        void rollback() {
            ensureOpen();
            if (autoCommit) throw new IllegalStateException("rollback in autoCommit mode");
            working = committed.copy();
        }

        void ensureOpen() {
            if (closed) throw new IllegalStateException("connection already closed");
        }

        @Override public void close() { closed = true; }
    }

    /** 业务操作：同一连接内完成"插入 + 可能失败的第二插入"，异常则回滚。 */
    static boolean transfer(FakeConnection connection, String first, String second) {
        try {
            connection.setAutoCommit(false);
            connection.executeUpdate("INSERT INTO t(name) VALUES(?)", first);
            connection.executeUpdate("INSERT INTO t(name) VALUES(?)", second);
            connection.commit();
            return true;
        } catch (RuntimeException failure) {
            connection.rollback();
            return false;
        }
    }

    public static void main(String[] args) {
        try (FakeConnection connection = new FakeConnection()) {
            // 1) 事务提交：两条都成功
            check(transfer(connection, "alice", "bob"), "正常事务应提交成功");
            check(connection.executeQueryCount("SELECT COUNT(*) FROM t") == 2, "提交后应有 2 行");

            // 2) 事务回滚：第二条与已有名字重复 → 第一条也不能保留
            check(!transfer(connection, "carol", "alice"), "重复插入应失败");
            check(connection.executeQueryCount("SELECT COUNT(*) FROM t") == 2, "回滚后应仍为 2 行");
            check(!connection.queryNames().contains("carol"), "回滚后第一条也应被撤销");

            // 3) 参数化：注入字符串作为字面值写入，不被当作 SQL
            String injection = "x'); DROP TABLE t; --";
            connection.setAutoCommit(true);
            int updated = connection.executeUpdate("INSERT INTO t(name) VALUES(?)", injection);
            check(updated == 1, "参数化写入应成功");
            check(connection.executeQueryCount("SELECT COUNT(*) FROM t") == 3, "注入字符串应按字面值存入");
            check(connection.queryNames().contains(injection), "注入字符串不应改变 SQL 语义");

            // 4) 同连接提交/回滚语义：autoCommit 模式下不能 rollback
            boolean illegal = false;
            try { connection.rollback(); } catch (IllegalStateException expected) { illegal = true; }
            check(illegal, "autoCommit 模式 rollback 应报错");

            // 5) 关闭后不可再用（资源关闭检查）
            connection.close();
            boolean closedUse = false;
            try { connection.executeQueryCount("SELECT COUNT(*) FROM t"); }
            catch (IllegalStateException expected) { closedUse = true; }
            check(closedUse, "关闭后使用应报错");
        }

        // 6) 未关闭连接会被 try-with-resources 自动关闭
        FakeConnection leaked = new FakeConnection();
        try (FakeConnection managed = leaked) {
            managed.setAutoCommit(true);
            managed.executeUpdate("INSERT INTO t(name) VALUES(?)", "x");
        }
        check(leaked.closed, "try-with-resources 应关闭连接");

        System.out.println("PASS JdbcDemo: parameter binding, commit, rollback, autoCommit rule, close");
    }
}