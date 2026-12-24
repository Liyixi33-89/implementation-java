package cfg;

import cfg.ConfigModels.*;

import static cfg.ConfigModels.check;

import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置中心存储：版本化发布（乐观锁 expectedVersion）、回滚（发布新版本，不删历史）、
 * 类型校验、审计、WAL 重放。所有写操作串行化保证版本号单调。
 */
public final class ConfigStore {
    private final Path walFile;
    private final Object lock = new Object();
    private final Map<String, ConfigEntry> configs = new LinkedHashMap<>();
    private final List<AuditEntry> audits = new ArrayList<>();

    public ConfigStore(Path walFile) {
        this.walFile = walFile;
        if (walFile != null && Files.exists(walFile)) replay();
    }

    public Object lock() { return lock; }

    public ConfigEntry create(String key, ConfigType type, String initialValue, String operator, long nowMs) {
        synchronized (lock) {
            if (configs.containsKey(key)) throw new IllegalStateException("配置已存在: " + key);
            ConfigEntry entry = new ConfigEntry(key, type, initialValue);
            configs.put(key, entry);
            audits.add(new AuditEntry(key, -1, 0, operator, "CREATE", "", nowMs));
            appendWal("CREATE", key, type.name(), initialValue, operator, String.valueOf(nowMs));
            return entry;
        }
    }

    public ConfigEntry get(String key) {
        synchronized (lock) {
            ConfigEntry entry = configs.get(key);
            if (entry == null) throw new ConfigNotFoundException("配置不存在: " + key);
            return entry;
        }
    }

    public List<String> keys() {
        synchronized (lock) { return new ArrayList<>(configs.keySet()); }
    }

    /**
     * 发布新值：expectedVersion 必须等于当前版本（乐观锁）；值按类型校验；成功则版本 +1 并存历史。
     */
    public ConfigVersion publish(String key, long expectedVersion, String operator, String newValue,
                                 String comment, long nowMs) {
        synchronized (lock) {
            ConfigEntry entry = configs.get(key);
            if (entry == null) throw new ConfigNotFoundException("配置不存在: " + key);
            if (entry.currentVersion != expectedVersion) {
                throw new VersionConflictException(expectedVersion, entry.currentVersion);
            }
            try {
                new ConfigValue(entry.type, newValue);
            } catch (IllegalArgumentException e) {
                throw new ValidationException(e.getMessage());
            }
            long nextVersion = entry.currentVersion + 1;
            ConfigVersion version = new ConfigVersion(key, nextVersion, newValue, operator, nowMs, comment);
            entry.currentValue = newValue;
            entry.currentVersion = nextVersion;
            entry.history.put(nextVersion, version);
            audits.add(new AuditEntry(key, expectedVersion, nextVersion, operator, "PUBLISH", comment, nowMs));
            appendWal("PUBLISH", key, String.valueOf(nextVersion), newValue, operator, comment, String.valueOf(nowMs));
            return version;
        }
    }

    /** 回滚到指定历史版本：以“发布新版本”的方式落地，历史只增不删。 */
    public ConfigVersion rollback(String key, long expectedVersion, long targetVersion, String operator,
                                  String comment, long nowMs) {
        synchronized (lock) {
            ConfigEntry entry = configs.get(key);
            if (entry == null) throw new ConfigNotFoundException("配置不存在: " + key);
            if (entry.currentVersion != expectedVersion) {
                throw new VersionConflictException(expectedVersion, entry.currentVersion);
            }
            ConfigVersion target = targetVersion == 0
                    ? new ConfigVersion(key, 0, entry.initialValue, operator, 0, "initial")
                    : entry.history.get(targetVersion);
            if (target == null) throw new IllegalArgumentException("目标版本不存在: " + targetVersion);
            long nextVersion = entry.currentVersion + 1;
            ConfigVersion rolled = new ConfigVersion(key, nextVersion, target.value(), operator, nowMs, comment);
            entry.currentValue = target.value();
            entry.currentVersion = nextVersion;
            entry.history.put(nextVersion, rolled);
            audits.add(new AuditEntry(key, targetVersion, nextVersion, operator, "ROLLBACK", comment, nowMs));
            appendWal("PUBLISH", key, String.valueOf(nextVersion), target.value(), operator,
                    comment == null ? "" : comment, String.valueOf(nowMs));
            return rolled;
        }
    }

    /** 版本变更通知：返回当前版本（客户端按版本拉取/增量更新）。 */
    public ConfigVersion latest(String key) {
        synchronized (lock) {
            ConfigEntry entry = get(key);
            return entry.currentVersion == 0
                    ? new ConfigVersion(key, 0, entry.currentValue, "system", 0, "initial")
                    : entry.history.get(entry.currentVersion);
        }
    }

    public List<AuditEntry> audits() {
        synchronized (lock) { return new ArrayList<>(audits); }
    }

    public List<AuditEntry> audits(String key) {
        synchronized (lock) {
            List<AuditEntry> result = new ArrayList<>();
            for (AuditEntry a : audits) if (a.key().equals(key)) result.add(a);
            return result;
        }
    }

    private void appendWal(String op, String... fields) {
        if (walFile == null) return;
        StringBuilder sb = new StringBuilder(op);
        for (String f : fields) sb.append('\t').append(f == null ? "" : f.replace('\t', ' ').replace('\n', ' '));
        try {
            if (walFile.getParent() != null) Files.createDirectories(walFile.getParent());
            try (FileChannel ch = FileChannel.open(walFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ch.write(java.nio.ByteBuffer.wrap((sb + "\n").getBytes(StandardCharsets.UTF_8)));
                ch.force(false);
            }
        } catch (Exception e) {
            throw new IllegalStateException("WAL 写入失败", e);
        }
    }

    private void replay() {
        try {
            for (String line : Files.readAllLines(walFile, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                String[] p = line.split("\t", -1);
                if ("CREATE".equals(p[0])) {
                    ConfigEntry e = new ConfigEntry(p[1], ConfigType.valueOf(p[2]), p[3]);
                    e.currentValue = p[3];
                    configs.put(p[1], e);
                } else if ("PUBLISH".equals(p[0])) {
                    ConfigEntry entry = configs.get(p[1]);
                    if (entry == null) continue;
                    long version = Long.parseLong(p[2]);
                    ConfigVersion cv = new ConfigVersion(p[1], version, p[3], p[4], Long.parseLong(p[6]), p[5]);
                    entry.history.put(version, cv);
                    if (version > entry.currentVersion) {
                        entry.currentVersion = version;
                        entry.currentValue = p[3];
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("WAL 重放失败", e);
        }
    }

    public static void main(String[] args) {
        ConfigStore store = new ConfigStore(null);
        store.create("timeout", ConfigType.INT, "3000", "admin", 0);
        ConfigVersion v1 = store.publish("timeout", 0, "ops", "5000", "raise", 10);
        check(v1.version() == 1 && store.get("timeout").currentVersion == 1, "发布应 v1");
        boolean conflict = false;
        try { store.publish("timeout", 0, "ops", "6000", "stale", 20); }
        catch (VersionConflictException e) { conflict = true; }
        check(conflict, "旧版本发布应冲突");
        ConfigVersion rolled = store.rollback("timeout", 1, 0, "ops", "rollback", 30);
        check(rolled.version() == 2 && "3000".equals(rolled.value()), "回滚应生成新版本且值回到初始");
        System.out.println("PASS cfg.ConfigStore: create, publish, version conflict, rollback as new version");
    }
}
