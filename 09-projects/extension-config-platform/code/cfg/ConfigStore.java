package cfg;

import cfg.ConfigModels.*;

import static cfg.ConfigModels.check;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置中心存储：版本化发布（乐观锁 expectedVersion）、回滚（发布新版本，不删历史）、
 * 类型校验、审计、WAL 重放。所有写操作串行化保证版本号单调。
 *
 * 一致性要点（审查修复）：
 * - **WAL 先写、内存后改**（CFG-001）：WAL 写失败时内存/审计保持原状，不会出现「接口报 500 但状态已变」；
 * - **重放恢复审计**（CFG-002）：CREATE/PUBLISH/ROLLBACK 记录都带审计所需字段；
 * - **字段编码**（CFG-008）：值/注释/操作者用 base64 编码（前缀 `b64:`），制表符/换行/中文原样还原；
 * - **部分写入**（CFG-012）：循环写完整 ByteBuffer，写到 0 字节抛错；
 * - **残缺尾记录**（CFG-013）：重放时截断最后一条不完整行并继续（启动不失败），坏行不计入状态。
 */
public final class ConfigStore {
    private static final String B64_PREFIX = "b64:";

    private final Path walFile;
    private final Object lock = new Object();
    private final Map<String, ConfigEntry> configs = new LinkedHashMap<>();
    private final List<AuditEntry> audits = new ArrayList<>();
    /** 重放时被截断的残缺尾记录（诊断用）。 */
    private volatile boolean truncatedOnLoad;
    /** WAL 持久化结果不确定（部分写入/force 失败）后置 true：fail-stop，拒绝后续写入。 */
    private volatile boolean walBroken;

    public ConfigStore(Path walFile) {
        this.walFile = walFile;
        if (walFile != null && Files.exists(walFile)) replay();
    }

    public Object lock() { return lock; }

    /** 上次加载是否丢弃了残缺尾记录。 */
    public boolean truncatedOnLoad() { return truncatedOnLoad; }

    /** WAL 持久化结果不确定后是否为 fail-stop（拒绝继续写入）。 */
    public boolean walBroken() { return walBroken; }

    public ConfigEntry create(String key, ConfigType type, String initialValue, String operator, long nowMs) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("key 不能为空");
        synchronized (lock) {
            ensureWritable();
            if (configs.containsKey(key)) throw new IllegalStateException("配置已存在: " + key);
            ConfigEntry entry = new ConfigEntry(key, type, initialValue); // 先校验（不合法不写 WAL）
            appendWal("CREATE", key, type.name(), initialValue, operator, String.valueOf(nowMs));
            configs.put(key, entry);                                       // WAL 成功后才改内存
            audits.add(new AuditEntry(key, -1, 0, operator, "CREATE", "", nowMs));
            return entry.snapshot(); // 不泄露内部可变对象（否则调用方可绕过版本控制/审计/WAL）
        }
    }

    /** 读取快照（防御性拷贝）：调用方修改返回值不会影响存储内部状态。 */
    public ConfigEntry get(String key) {
        synchronized (lock) {
            ConfigEntry entry = configs.get(key);
            if (entry == null) throw new ConfigNotFoundException("配置不存在: " + key);
            return entry.snapshot();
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
            ensureWritable();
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
            appendWal("PUBLISH", key, String.valueOf(nextVersion), String.valueOf(expectedVersion), "PUBLISH",
                    newValue, operator, comment == null ? "" : comment, String.valueOf(nowMs));
            entry.currentValue = newValue;
            entry.currentVersion = nextVersion;
            entry.history.put(nextVersion, version);
            audits.add(new AuditEntry(key, expectedVersion, nextVersion, operator, "PUBLISH", comment, nowMs));
            return version;
        }
    }

    /** 回滚到指定历史版本：以“发布新版本”的方式落地，历史只增不删。 */
    public ConfigVersion rollback(String key, long expectedVersion, long targetVersion, String operator,
                                  String comment, long nowMs) {
        synchronized (lock) {
            ensureWritable();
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
            appendWal("PUBLISH", key, String.valueOf(nextVersion), String.valueOf(expectedVersion), "ROLLBACK",
                    target.value(), operator, comment == null ? "" : comment, String.valueOf(nowMs));
            entry.currentValue = target.value();
            entry.currentVersion = nextVersion;
            entry.history.put(nextVersion, rolled);
            audits.add(new AuditEntry(key, targetVersion, nextVersion, operator, "ROLLBACK", comment, nowMs));
            return rolled;
        }
    }

    /** 版本变更通知：返回当前版本（客户端按版本拉取/增量更新）。 */
    public ConfigVersion latest(String key) {
        synchronized (lock) {
            ConfigEntry entry = configs.get(key);
            if (entry == null) throw new ConfigNotFoundException("配置不存在: " + key);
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

    // ---- WAL ----

    /**
     * 写 WAL：字段 base64 编码（避免制表符/换行破坏原值），循环写完整 buffer。
     *
     * 持久化结果不确定（CFG-014）：如果**写入了部分字节或 force() 失败**，调用方收到失败、
     * 内存也不更新，但文件里可能已经留下完整/半条记录 → 重启后可能被重放成功（与调用方看到的失败矛盾）。
     * 处理：一旦写入/force 失败，把 store 标记为不可继续写入（fail-stop），后续写操作直接拒绝，
     * 必须先重启（重放修复残缺尾记录）再继续，避免「失败请求后又被重放」的不确定窗口。
     */
    private void appendWal(String op, String... fields) {
        if (walFile == null) return;
        StringBuilder sb = new StringBuilder(op);
        for (String f : fields) sb.append('\t').append(encode(f));
        byte[] bytes = (sb + "\n").getBytes(StandardCharsets.UTF_8);
        boolean wroteAny = false;
        try {
            if (walFile.getParent() != null) Files.createDirectories(walFile.getParent());
            try (FileChannel ch = FileChannel.open(walFile, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    int n = ch.write(buf); // FileChannel.write 单次调用不保证写完整个 buffer
                    if (n <= 0) throw new IllegalStateException("WAL 写入未推进（磁盘满/只读？）");
                    wroteAny = true;
                }
                ch.force(false);
            }
        } catch (Exception e) {
            // 可能已写入部分/全部字节，或 force 失败 → 持久化结果不确定：fail-stop，拒绝后续写入
            walBroken = true;
            throw new IllegalStateException("WAL 持久化结果不确定（已写入=" + wroteAny + "，已标记不可写，需重启恢复）", e);
        }
    }

    /** WAL 失败后禁止继续写入（必须重启让重放/截断修复）。 */
    private void ensureWritable() {
        if (walBroken) {
            throw new IllegalStateException("WAL 持久化状态不确定，配置存储已停止写入（需重启恢复）");
        }
    }

    private static String encode(String value) {
        if (value == null) return "";
        return B64_PREFIX + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String field) {
        if (field == null || field.isEmpty()) return "";
        if (!field.startsWith(B64_PREFIX)) return field; // 兼容旧格式（未编码）
        try {
            return new String(Base64.getDecoder().decode(field.substring(B64_PREFIX.length())), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return field; // 编码损坏：保留原样而不是崩溃
        }
    }

    private void replay() {
        try {
            byte[] all = Files.readAllBytes(walFile);
            // 残缺尾记录：最后一行没有以 \n 结尾（崩溃时只写了半行）→ 截断到最后一个完整行
            int lastNewline = -1;
            for (int i = all.length - 1; i >= 0; i--) {
                if (all[i] == '\n') { lastNewline = i; break; }
            }
            if (lastNewline != all.length - 1) {
                truncatedOnLoad = true;
                try (FileChannel ch = FileChannel.open(walFile, StandardOpenOption.WRITE)) {
                    ch.truncate(lastNewline + 1); // -1 → 0：整个文件都是半行，清空
                    ch.force(false);
                }
            }
            String content = new String(all, 0, lastNewline + 1, StandardCharsets.UTF_8);
            String[] lines = content.split("\n", -1);
            for (String line : lines) {
                if (line.isBlank()) continue;
                replayLine(line);
            }
        } catch (Exception e) {
            throw new IllegalStateException("WAL 重放失败", e);
        }
    }

    /** 重放单条记录：恢复配置/历史/审计（审计是治理能力的一部分，不能只恢复值）。 */
    private void replayLine(String line) {
        String[] raw = line.split("\t", -1);
        for (int i = 1; i < raw.length; i++) raw[i] = decode(raw[i]); // 所有字段统一解码（appendWal 全编码）
        String[] p = raw;
        switch (p[0]) {
            case "CREATE" -> {
                String key = p[1];
                ConfigType type = ConfigType.valueOf(p[2]);
                String initialValue = p[3];
                String operator = p[4];
                long atMs = Long.parseLong(p[5]);
                ConfigEntry e = new ConfigEntry(key, type, initialValue);
                configs.put(key, e);
                audits.add(new AuditEntry(key, -1, 0, operator, "CREATE", "", atMs));
            }
            case "PUBLISH" -> {
                String key = p[1];
                ConfigEntry entry = configs.get(key);
                if (entry == null) return;
                long version = Long.parseLong(p[2]);
                long fromVersion = p.length > 3 ? Long.parseLong(p[3]) : version - 1;
                String action = p.length > 4 && !p[4].isEmpty() ? p[4] : "PUBLISH";
                String value = p[5];
                String operator = p[6];
                String comment = p.length > 7 ? p[7] : "";
                long atMs = p.length > 8 ? Long.parseLong(p[8]) : 0L;
                ConfigVersion cv = new ConfigVersion(key, version, value, operator, atMs, comment);
                entry.history.put(version, cv);
                if (version > entry.currentVersion) {
                    entry.currentVersion = version;
                    entry.currentValue = value;
                }
                audits.add(new AuditEntry(key, fromVersion, version, operator, action, comment, atMs));
            }
            default -> { /* 未知操作忽略（前向兼容） */ }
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
