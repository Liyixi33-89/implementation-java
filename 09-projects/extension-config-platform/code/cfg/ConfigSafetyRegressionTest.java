package cfg;

import cfg.ConfigModels.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static cfg.ConfigModels.check;

/**
 * 配置治理审查问题回归验收（CFG-001/002/003/006/007/008/009/012/013）：
 * 1) CFG-001 WAL 写失败 → 内存/审计不变（不会接口报错但状态已变）；
 * 2) CFG-002 重启后审计也恢复（不只恢复值）；
 * 3) CFG-008 含制表符/换行/中文的值重放后原样还原；
 * 4) CFG-013 残缺尾记录（崩溃时半行）→ 启动不失败，截断坏行后继续；
 * 5) CFG-009 get() 返回快照：改返回值不影响存储；
 * 6) CFG-003 严格 JSON：{invalid} 等非法结构被拒；
 * 7) CFG-006/007 客户端并发 refresh + subscribe 不丢事件，lastSyncVersion 推进。
 */
public final class ConfigSafetyRegressionTest {
    public static void main(String[] args) throws Exception {
        walFailureKeepsMemoryUnchanged();
        replayRestoresAudits();
        specialCharsRoundTrip();
        truncatedTailRecovered();
        snapshotIsolation();
        strictJsonRejectsMalformed();
        concurrentClientRefresh();
        System.out.println("PASS cfg.ConfigSafetyRegressionTest: wal-fail rollback, audit replay, encoding, truncated tail, snapshot, strict json, concurrent client");
    }

    /** CFG-001：WAL 不可写（路径是目录）→ create/publish 抛错且内存不变。 */
    private static void walFailureKeepsMemoryUnchanged() throws Exception {
        Path dir = Files.createTempDirectory("cfg-wal-fail-");
        try {
            Path walPath = dir.resolve("blocked.wal");
            ConfigStore store = new ConfigStore(walPath);
            store.create("k", ConfigType.INT, "1", "admin", 0);
            // 把 WAL 换成目录，后续 append 必失败（FileChannel.open 打不开目录）
            Files.delete(walPath);
            Files.createDirectory(walPath);
            boolean failed = false;
            try { store.publish("k", 0, "ops", "2", "x", 1); }
            catch (IllegalStateException e) { failed = true; }
            check(failed, "WAL 写失败应抛错");
            ConfigEntry after = store.get("k");
            check(after.currentVersion == 0 && "1".equals(after.currentValue),
                    "WAL 失败后内存不得变: v=" + after.currentVersion + " value=" + after.currentValue);
            check(store.audits("k").size() == 1, "WAL 失败后审计不得新增: " + store.audits("k").size());
        } finally {
            deleteDir(dir);
        }
    }

    /** CFG-002：重开后审计（CREATE/PUBLISH/ROLLBACK）都在。 */
    private static void replayRestoresAudits() throws Exception {
        Path dir = Files.createTempDirectory("cfg-audit-");
        try {
            Path wal = dir.resolve("cfg.wal");
            ConfigStore store = new ConfigStore(wal);
            store.create("k", ConfigType.INT, "1", "admin", 0);
            store.publish("k", 0, "ops", "2", "raise", 10);
            store.rollback("k", 1, 0, "ops", "back", 20);
            check(store.audits("k").size() == 3, "运行期审计 3 条");

            ConfigStore reopened = new ConfigStore(wal);
            List<AuditEntry> audits = reopened.audits("k");
            check(audits.size() == 3, "重放后审计应恢复 3 条: " + audits.size());
            check(audits.get(0).action().equals("CREATE") && audits.get(1).action().equals("PUBLISH")
                    && audits.get(2).action().equals("ROLLBACK"), "审计动作应按序恢复: " + audits);
            check(audits.get(1).operator().equals("ops") && audits.get(1).comment().equals("raise"),
                    "审计字段（operator/comment）应恢复: " + audits.get(1));
        } finally {
            deleteDir(dir);
        }
    }

    /** CFG-008：含制表符/换行/中文的值重放后原样。 */
    private static void specialCharsRoundTrip() throws Exception {
        Path dir = Files.createTempDirectory("cfg-enc-");
        try {
            Path wal = dir.resolve("cfg.wal");
            String tricky = "第一行\t带制表符\n第二行 \"引号\" \\反斜杠";
            ConfigStore store = new ConfigStore(wal);
            store.create("s", ConfigType.STRING, "init", "甲\t乙", 0);
            store.publish("s", 0, "ops\t员", tricky, "注释\n含换行\t", 10);

            ConfigStore reopened = new ConfigStore(wal);
            // create 后 publish，最终值应为 tricky；操作者/注释也应原样
            ConfigVersion latest = reopened.latest("s");
            check(tricky.equals(latest.value()), "特殊字符值应原样还原: [" + latest.value() + "]");
            check("ops\t员".equals(latest.operator()), "操作者含制表符应原样: [" + latest.operator() + "]");
            check("注释\n含换行\t".equals(latest.comment()), "注释含换行应原样: [" + latest.comment() + "]");
            check(reopened.audits("s").get(0).operator().equals("甲\t乙"), "创建操作者也应还原");
        } finally {
            deleteDir(dir);
        }
    }

    /** CFG-013：文件末尾是半行（崩溃时只写了部分）→ 启动不失败，截断后继续。 */
    private static void truncatedTailRecovered() throws Exception {
        Path dir = Files.createTempDirectory("cfg-trunc-");
        try {
            Path wal = dir.resolve("cfg.wal");
            ConfigStore store = new ConfigStore(wal);
            store.create("k", ConfigType.INT, "1", "admin", 0);
            store.publish("k", 0, "ops", "2", "ok", 10);
            // 追加一段没有换行的残缺记录（模拟写一半崩溃）
            Files.write(wal, "PUBLISH\tb64:!!!".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
            ConfigStore reopened = new ConfigStore(wal);
            check(reopened.truncatedOnLoad(), "应检测到残缺尾记录");
            check(reopened.get("k").currentVersion == 1 && reopened.get("k").currentValue.equals("2"),
                    "完整记录仍应恢复: " + reopened.get("k").currentVersion + "/" + reopened.get("k").currentValue);
            // 截断后还能继续写
            reopened.publish("k", 1, "ops", "3", "after", 20);
            check(reopened.get("k").currentVersion == 2, "截断后可继续写入");
        } finally {
            deleteDir(dir);
        }
    }

    /** CFG-009：get() 返回快照，改它不影响存储。 */
    private static void snapshotIsolation() {
        ConfigStore store = new ConfigStore(null);
        store.create("k", ConfigType.INT, "1", "admin", 0);
        store.publish("k", 0, "ops", "2", "x", 1);
        ConfigEntry snap = store.get("k");
        snap.currentValue = "hacked";
        snap.currentVersion = 99;
        snap.history.clear();
        ConfigEntry real = store.get("k");
        check(real.currentVersion == 1 && "2".equals(real.currentValue) && real.history.size() == 1,
                "改快照不得影响存储: v=" + real.currentVersion + " value=" + real.currentValue);
    }

    /** CFG-003：严格 JSON 校验拒绝畸形结构。 */
    private static void strictJsonRejectsMalformed() {
        ConfigStore store = new ConfigStore(null);
        store.create("j", ConfigType.JSON, "{\"a\":1}", "admin", 0);
        for (String bad : List.of("{invalid}", "{\"a\":}", "[1,2", "{\"a\":1,}", "{'a':1}", "{\"a\":01}")) {
            boolean rejected = false;
            try { store.publish("j", 0, "ops", bad, "bad", 1); }
            catch (ValidationException e) { rejected = true; }
            check(rejected, "畸形 JSON 应被拒: " + bad);
        }
        check(store.get("j").currentVersion == 0, "被拒绝的发布不得改版本");
    }

    /** CFG-006/007：多线程并发 refresh/subscribe，订阅不丢事件，lastSyncVersion 推进。 */
    private static void concurrentClientRefresh() throws Exception {
        ConfigStore store = new ConfigStore(null);
        store.create("k", ConfigType.INT, "0", "admin", 0);
        store.publish("k", 0, "ops", "1", "v1", 1);
        ConfigClient client = new ConfigClient(store);
        AtomicInteger events = new AtomicInteger();
        client.subscribe("k", (key, v) -> events.incrementAndGet());

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        for (int j = 0; j < 50; j++) {
                            client.refresh("k");
                            client.get("k");
                        }
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(20, TimeUnit.SECONDS), "并发刷新超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(events.get() == 1, "并发刷新同一版本只应触发 1 次回调: " + events.get());
        check(client.get("k").version() == 1 && client.lastSyncVersion() == 1,
                "缓存与 lastSyncVersion 应同步: " + client.get("k") + " sync=" + client.lastSyncVersion());
        check(client.trace().size() == 1, "trace 应只记 1 条更新: " + client.trace());
    }

    private static void deleteDir(Path dir) {
        try {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }
}
