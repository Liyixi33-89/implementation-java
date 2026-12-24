package cfg;

import cfg.ConfigModels.*;

import java.nio.file.Files;
import java.nio.file.Path;

import static cfg.ConfigModels.check;

/**
 * 配置中心存储专项验收：版本化发布、乐观锁冲突、类型校验、回滚生成新版本、审计、WAL 重放。
 */
public final class ConfigStoreTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("cfg-store-");
        try {
            Path wal = dir.resolve("cfg.wal");
            ConfigStore store = new ConfigStore(wal);
            store.create("rate", ConfigType.INT, "100", "admin", 0);
            store.create("flag", ConfigType.BOOL, "false", "admin", 0);
            store.create("rules", ConfigType.JSON, "{\"a\":1}", "admin", 0);

            // 1) 发布版本单调递增
            ConfigVersion v1 = store.publish("rate", 0, "ops", "200", "raise", 10);
            check(v1.version() == 1 && v1.value().equals("200"), "发布应 v1");
            ConfigVersion v2 = store.publish("rate", 1, "ops", "300", "raise", 20);
            check(v2.version() == 2 && store.get("rate").currentVersion == 2, "发布应 v2");

            // 2) 乐观锁：旧版本 409 语义
            boolean conflict = false;
            try { store.publish("rate", 1, "ops", "999", "stale", 30); }
            catch (VersionConflictException e) { conflict = e.expected == 1 && e.actual == 2; }
            check(conflict, "旧 expectedVersion 应 VersionConflict");

            // 3) 类型校验
            boolean bad = false;
            try { store.publish("rate", 2, "ops", "abc", "bad", 40); } catch (ValidationException e) { bad = true; }
            check(bad, "非法 INT 发布应 ValidationException");
            bad = false;
            try { store.publish("flag", 0, "ops", "yes", "bad", 40); } catch (ValidationException e) { bad = true; }
            check(bad, "非法 BOOL 发布应 ValidationException");
            bad = false;
            try { store.publish("rules", 0, "ops", "oops", "bad", 40); } catch (ValidationException e) { bad = true; }
            check(bad, "非法 JSON 发布应 ValidationException");
            check(store.get("rate").currentVersion == 2, "校验失败不得改版本: " + store.get("rate").currentVersion);

            // 4) 回滚为发布新版本（历史保留）
            ConfigVersion v3 = store.rollback("rate", 2, 0, "ops", "rollback to initial", 50);
            check(v3.version() == 3 && v3.value().equals("100"), "回滚应生成 v3=100: " + v3);
            check(store.get("rate").history.containsKey(1L) && store.get("rate").history.containsKey(2L),
                    "回滚不得删除历史版本");
            ConfigVersion v4 = store.rollback("rate", 3, 1, "ops", "rollback to v1", 60);
            check(v4.version() == 4 && v4.value().equals("200"), "回滚到 v1 应生成 v4=200");

            // 5) 审计：每个动作都有记录
            check(store.audits("rate").size() == 5, "rate 审计应有 5 条（CREATE + 2 发布 + 2 回滚；失败不记审计）: " + store.audits("rate").size());
            check(store.audits("rate").stream().anyMatch(a -> a.action().equals("ROLLBACK")), "应含 ROLLBACK 审计");

            // 6) 未知 key
            boolean missing = false;
            try { store.get("nope"); } catch (ConfigNotFoundException e) { missing = true; }
            check(missing, "未知 key 应 ConfigNotFoundException");

            // 7) WAL 重放：重开后版本、当前值、历史一致
            ConfigStore reopened = new ConfigStore(wal);
            check(reopened.get("rate").currentVersion == 4 && reopened.get("rate").currentValue.equals("200"),
                    "重放后当前版本应为 v4=200: " + reopened.get("rate").currentVersion + "/" + reopened.get("rate").currentValue);
            check(reopened.get("rate").history.size() == 4, "重放后历史应含 v1..v4: " + reopened.get("rate").history.size());
            check(reopened.get("flag").currentVersion == 0, "未发布配置应保持 v0");
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
        System.out.println("PASS cfg.ConfigStoreTest: monotonic versions, CAS conflict, validation, rollback-as-new-version, audit, WAL replay");
    }
}
