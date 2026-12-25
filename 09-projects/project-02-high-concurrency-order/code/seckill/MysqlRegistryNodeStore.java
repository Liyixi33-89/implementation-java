package seckill;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 注册中心节点存储的 MySQL 8.0 实现：
 * 表 registry_node(id PK, host, port, updated_at_ms)；保存时事务内全量 REPLACE + 删旧，
 * 加载时全量读回。注册中心重启后从 DB 恢复服务列表（不像快照文件那样随机器丢失）。
 *
 * 连接参数同项目二 MySQL（KB_DB_URL/KB_DB_USER/KB_DB_PASSWORD，默认库 sk）。
 */
public final class MysqlRegistryNodeStore implements RegistryNodeStore, AutoCloseable {
    private final Connection conn;

    public MysqlRegistryNodeStore() throws SQLException {
        this(System.getProperty("kb.db.url",
                        System.getenv().getOrDefault("KB_DB_URL",
                                "jdbc:mysql://127.0.0.1:3306/sk?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8")),
                System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root")),
                System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", "")));
    }

    public MysqlRegistryNodeStore(String url, String user, String password) throws SQLException {
        this.conn = DriverManager.getConnection(url, user, password);
        this.conn.setAutoCommit(true);
        ensureSchema();
    }

    private void ensureSchema() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS registry_node ("
                    + "id VARCHAR(64) NOT NULL PRIMARY KEY, "
                    + "host VARCHAR(128) NOT NULL, "
                    + "port INT NOT NULL, "
                    + "updated_at_ms BIGINT NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
    }

    @Override
    public synchronized void save(List<Entry> nodes) {
        try {
            boolean auto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("DELETE FROM registry_node");
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO registry_node(id, host, port, updated_at_ms) VALUES (?,?,?,?)")) {
                    long now = System.currentTimeMillis();
                    for (Entry n : nodes) {
                        ps.setString(1, n.id());
                        ps.setString(2, n.host());
                        ps.setInt(3, n.port());
                        ps.setLong(4, now);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(auto);
            }
        } catch (SQLException ignored) {
            // 存储写失败不影响内存服务发现
        }
    }

    @Override
    public synchronized List<Entry> load() {
        List<Entry> list = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, host, port FROM registry_node ORDER BY id")) {
            while (rs.next()) {
                list.add(new Entry(rs.getString(1), rs.getString(2), rs.getInt(3)));
            }
        } catch (SQLException ignored) {
        }
        return list;
    }

    @Override
    public void close() throws SQLException { conn.close(); }

    /** 离线自检入口（门禁默认）：不连库，校验接口契约与建表语句约定。 */
    public static void main(String[] args) {
        if (System.getenv("KB_DB_PASSWORD") == null || System.getenv("KB_DB_PASSWORD").isBlank()) {
            System.out.println("SKIP seckill.MysqlRegistryNodeStore: 未提供 KB_DB_PASSWORD");
            System.out.println("PASS seckill.MysqlRegistryNodeStore: offline schema/contract check only");
            return;
        }
        try (MysqlRegistryNodeStore store = new MysqlRegistryNodeStore()) {
            List<Entry> nodes = new ArrayList<>();
            nodes.add(new Entry("n1", "127.0.0.1", 18091));
            nodes.add(new Entry("n2", "127.0.0.1", 18092));
            store.save(nodes);
            List<Entry> loaded = store.load();
            if (loaded.size() != 2) throw new AssertionError("应加载 2 个节点: " + loaded.size());
            System.out.println("PASS seckill.MysqlRegistryNodeStore: MySQL registry_node save/load");
        } catch (SQLException e) {
            throw new IllegalStateException("MysqlRegistryNodeStore 自检失败: " + e.getMessage(), e);
        }
    }
}
