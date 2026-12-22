import java.util.HashMap;
import java.util.Map;

public final class RedisConsistencyDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Db {
        final Map<String, String> rows = new HashMap<>();
        String read(String key) { return rows.get(key); }
        void write(String key, String value) { rows.put(key, value); }
    }

    static final class Cache {
        final Map<String, String> values = new HashMap<>();
        int deletes, sets;
        String get(String key) { return values.get(key); }
        void set(String key, String value) { sets++; values.put(key, value); }
        void delete(String key) { deletes++; values.remove(key); }
    }

    /** 方案 1：先删缓存再更新库（有窗口）。 */
    static void deleteThenWrite(String key, String value, Db db, Cache cache) {
        cache.delete(key);
        db.write(key, value);
    }

    /** 方案 2：先更新库再删缓存（Cache Aside 推荐），但仍可能脏读。 */
    static void writeThenDelete(String key, String value, Db db, Cache cache) {
        db.write(key, value);
        cache.delete(key);
    }

    /** 方案 3：延迟双删（缩小窗口但不是保证）。 */
    static void delayedDoubleDelete(String key, String value, Db db, Cache cache) {
        db.write(key, value);
        cache.delete(key);
        cache.delete(key); // 模拟延迟后的第二次删除
    }

    public static void main(String[] args) {
        // 1) 先删缓存再更新库的窗口：删除后、更新前，读请求把旧值回填
        Db db = new Db();
        db.rows.put("p1", "old");
        Cache cache = new Cache();
        cache.set("p1", "old"); // 预热
        cache.delete("p1");      // 步骤 1 删缓存
        // 并发读在更新前进入：读库拿到 old，回填缓存
        String stale = db.read("p1");
        cache.set("p1", stale);
        db.write("p1", "new");   // 步骤 2 更新库
        check("old".equals(cache.get("p1")) && "new".equals(db.read("p1")),
                "先删缓存方案：缓存与库不一致");
        check(cache.deletes == 1, "先删缓存方案有脏读窗口");

        // 2) 先更新库再删缓存的窗口：读在删除前拿到 old，删除后回填 old
        Db db2 = new Db();
        db2.rows.put("p1", "old");
        Cache cache2 = new Cache();
        cache2.set("p1", "old");
        // 并发读在更新后、删除前：缓存命中 old（还没删）
        String hitOld = cache2.get("p1");
        db2.write("p1", "new");
        cache2.delete("p1");
        // 如果读在删除后回填旧值，同样脏
        cache2.set("p1", hitOld);
        check("old".equals(cache2.get("p1")), "先更库后删缓存：回填旧值也会脏");

        // 3) 正确路径（无并发时）：先更新库再删缓存，读时回源拿到新值
        Db db3 = new Db();
        db3.rows.put("p1", "old");
        Cache cache3 = new Cache();
        cache3.set("p1", "old");
        writeThenDelete("p1", "new", db3, cache3);
        check(cache3.get("p1") == null && "new".equals(db3.read("p1")), "删除后缓存应为空");
        // 下次读回源拿到新值并回填
        String fresh = db3.read("p1");
        cache3.set("p1", fresh);
        check("new".equals(cache3.get("p1")), "回源后应拿到新值");

        // 4) 延迟双删：即使第一次删除后被回填，第二次删除也能清掉（但若第二次失败仍脏）
        Db db4 = new Db();
        db4.rows.put("p1", "old");
        Cache cache4 = new Cache();
        cache4.set("p1", "old");
        db4.write("p1", "new");
        cache4.delete("p1");
        cache4.set("p1", "old"); // 并发读回填旧值
        cache4.delete("p1");     // 延迟第二次删除
        check(cache4.get("p1") == null, "延迟双删后应清除脏值");

        // 5) 但延迟双删不是保证：第二次删除失败时仍脏
        Db db5 = new Db();
        db5.rows.put("p1", "old");
        Cache cache5 = new Cache();
        cache5.set("p1", "old");
        db5.write("p1", "new");
        cache5.delete("p1");
        cache5.set("p1", "old"); // 回填
        // 第二次删除失败（不执行），检查仍脏
        check("old".equals(cache5.get("p1")), "第二次删除失败时仍会脏");

        // 6) 最终兜底：TTL 到期后缓存失效，重新回源
        Db db6 = new Db();
        db6.rows.put("p1", "new");
        Cache cache6 = new Cache();
        cache6.set("p1", "old");
        // 模拟 TTL 到期：删除
        cache6.delete("p1");
        String refreshed = db6.read("p1");
        cache6.set("p1", refreshed);
        check("new".equals(cache6.get("p1")), "TTL 兜底后应回到新值");

        // 7) 更新库后订阅 binlog 删除缓存（异步但最终一致）：用"事件触发删除"模拟
        Db db7 = new Db();
        db7.rows.put("p1", "old");
        Cache cache7 = new Cache();
        cache7.set("p1", "old");
        db7.write("p1", "new");
        // 模拟异步消费 binlog 事件：删除缓存
        cache7.delete("p1");
        check(cache7.get("p1") == null, "binlog 订阅删除应清缓存");

        System.out.println("PASS RedisConsistencyDemo: delete-then-write window, write-then-delete window, delayed double delete, TTL fallback");
    }
}