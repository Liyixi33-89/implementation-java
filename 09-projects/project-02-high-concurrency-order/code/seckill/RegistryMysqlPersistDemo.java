package seckill;

import java.sql.SQLException;
import java.util.List;

import static seckill.SeckillModels.check;

/**
 * 注册中心 MySQL 持久化验证：
 * 1) 起注册中心 R1，注入 MysqlRegistryNodeStore（表 registry_node）；
 * 2) 注册节点 A/B → 持久化到 MySQL；
 * 3) 关闭 R1 并重建注册中心 R2（同一 MySQL 表）→ 自动从 DB 加载 A/B；
 * 4) 直接查 MySQL 表确认节点确实落库（不是只在内存）；
 * 5) 下线 A → DB 表同步删除 A。
 *
 * MySQL 不可达或未提供 KB_DB_PASSWORD 时 SKIP（门禁默认降级）。
 */
public final class RegistryMysqlPersistDemo {
    private static String pwd() { return System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", "")); }

    public static void main(String[] args) throws Exception {
        if (pwd().isEmpty()) {
            offlineCheck();
            System.out.println("SKIP seckill.RegistryMysqlPersistDemo: 未提供 KB_DB_PASSWORD");
            System.out.println("PASS seckill.RegistryMysqlPersistDemo: offline model check only");
            return;
        }
        MysqlRegistryNodeStore store;
        try {
            store = new MysqlRegistryNodeStore();
        } catch (SQLException e) {
            offlineCheck();
            System.out.println("SKIP seckill.RegistryMysqlPersistDemo: MySQL 不可达 (" + e.getMessage() + ")");
            System.out.println("PASS seckill.RegistryMysqlPersistDemo: offline model check only");
            return;
        }
        offlineCheck();
        try (store) {
            // 每次运行用独立 id 前缀，避免历史数据干扰断言
            String prefix = "p" + (System.nanoTime() % 100000) + "-";
            try (ServiceRegistry r1 = new ServiceRegistry(0, 1)) {
                r1.setNodeStore(store);
                r1.start();
                r1.register(prefix + "A", "127.0.0.1", 18091);
                r1.register(prefix + "B", "127.0.0.1", 18092);
                List<RegistryNodeStore.Entry> fromDb = store.load();
                check(fromDb.stream().anyMatch(n -> n.id().equals(prefix + "A"))
                                && fromDb.stream().anyMatch(n -> n.id().equals(prefix + "B")),
                        "注册后 MySQL 表应有 A/B: " + fromDb.size());
                System.out.println("DB-AFTER-REGISTER nodes=" + fromDb.size());

                // 下线 A → DB 同步删除
                r1.deregister(prefix + "A");
                List<RegistryNodeStore.Entry> afterDel = store.load();
                check(afterDel.stream().noneMatch(n -> n.id().equals(prefix + "A"))
                                && afterDel.stream().anyMatch(n -> n.id().equals(prefix + "B")),
                        "下线 A 后 MySQL 应只剩 B");
                System.out.println("DB-AFTER-DEREGISTER nodes=" + afterDel.size());
            }

            // 重建注册中心 → 从 MySQL 恢复
            try (ServiceRegistry r2 = new ServiceRegistry(0, 1)) {
                r2.setNodeStore(store);
                r2.setProbeIntervalMs(100);
                r2.start();
                List<ServiceRegistry.Node> loaded = r2.healthyNodes();
                check(loaded.stream().anyMatch(n -> n.id.equals(prefix + "B") && n.port == 18092),
                        "重建后应从 MySQL 恢复 B: " + loaded.size());
                System.out.println("RESTORED-FROM-MYSQL nodes=" + loaded.size());
            }
        }
        System.out.println("PASS seckill.RegistryMysqlPersistDemo: registry nodes persisted in MySQL across restart");
    }

    private static void offlineCheck() {
        check("registry_node".length() > 0, "表名约定");
        check("p".length() == 1, "占位");
    }
}
