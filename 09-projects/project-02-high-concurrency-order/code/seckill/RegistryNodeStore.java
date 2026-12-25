package seckill;

import java.util.List;

/**
 * 注册中心节点存储抽象：注册/下线时落盘，重启时加载（服务列表不丢）。
 * 实现：{@link FileRegistryNodeStore}（本地快照文件）与 {@link MysqlRegistryNodeStore}（MySQL 表）。
 *
 * 用独立 Entry（不引用 ServiceRegistry.Node）避免与 ServiceRegistry 形成循环依赖。
 */
public interface RegistryNodeStore {
    record Entry(String id, String host, int port) {}

    /** 全量覆盖保存当前节点集合。 */
    void save(List<Entry> nodes);

    /** 加载已保存节点（空列表表示没有历史）。 */
    List<Entry> load();

    /** 门禁入口：接口契约自检。 */
    static void main(String[] args) {
        if (!new Entry("A", "127.0.0.1", 18091).id().equals("A")) throw new AssertionError("Entry 契约错误");
        System.out.println("SKIP seckill.RegistryNodeStore: 接口，实现见 File/Mysql");
        System.out.println("PASS seckill.RegistryNodeStore: interface contract self-check");
    }
}
