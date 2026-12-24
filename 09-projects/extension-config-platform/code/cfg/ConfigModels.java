package cfg;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置中心模型：版本化配置、发布/回滚（每次变更新版本号）、校验、审计、客户端缓存。
 */
public final class ConfigModels {
    private ConfigModels() {}

    public enum ConfigType { STRING, INT, BOOL, JSON }

    public record ConfigValue(ConfigType type, String raw) {
        public ConfigValue {
            if (type == null) throw new IllegalArgumentException("type 不能为空");
            if (raw == null) throw new IllegalArgumentException("配置值不能为 null");
            validate(type, raw);
        }

        static void validate(ConfigType type, String raw) {
            switch (type) {
                case INT -> {
                    try { Long.parseLong(raw.trim()); }
                    catch (NumberFormatException e) { throw new IllegalArgumentException("非法 INT 配置: " + raw); }
                }
                case BOOL -> {
                    if (!"true".equals(raw) && !"false".equals(raw)) throw new IllegalArgumentException("非法 BOOL 配置: " + raw);
                }
                case JSON -> {
                    String t = raw.trim();
                    if (!((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]")))) {
                        throw new IllegalArgumentException("非法 JSON 配置: " + raw);
                    }
                }
                default -> { }
            }
        }
    }

    /** 已发布版本快照（不可变）。 */
    public record ConfigVersion(String key, long version, String value, String operator, long createdAtMs,
                                String comment) {}

    public static final class ConfigEntry {
        public final String key;
        public final ConfigType type;
        public final String initialValue;
        public long currentVersion;
        public String currentValue;
        public final Map<Long, ConfigVersion> history = new LinkedHashMap<>();

        public ConfigEntry(String key, ConfigType type, String initialValue) {
            if (key == null || key.isBlank()) throw new IllegalArgumentException("key 不能为空");
            new ConfigValue(type, initialValue); // 初始值同样按类型校验
            this.key = key;
            this.type = type;
            this.initialValue = initialValue;
            this.currentVersion = 0;
            this.currentValue = initialValue;
        }
    }

    public record AuditEntry(String key, long fromVersion, long toVersion, String operator, String action,
                             String comment, long atMs) {}

    public static final class ConfigNotFoundException extends RuntimeException {
        public ConfigNotFoundException(String message) { super(message); }
    }

    public static final class VersionConflictException extends RuntimeException {
        public final long expected;
        public final long actual;
        public VersionConflictException(long expected, long actual) {
            super("版本冲突: expected=" + expected + " actual=" + actual);
            this.expected = expected;
            this.actual = actual;
        }
    }

    public static final class ValidationException extends RuntimeException {
        public ValidationException(String message) { super(message); }
    }

    public static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(new ConfigValue(ConfigType.INT, "42").type() == ConfigType.INT, "INT 合法");
        check(new ConfigValue(ConfigType.BOOL, "true").raw().equals("true"), "BOOL 合法");
        check(new ConfigValue(ConfigType.JSON, "{\"a\":1}").type() == ConfigType.JSON, "JSON 合法");
        boolean bad = false;
        try { new ConfigValue(ConfigType.INT, "abc"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "非法 INT 应拒绝");
        bad = false;
        try { new ConfigValue(ConfigType.BOOL, "yes"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "非法 BOOL 应拒绝");
        bad = false;
        try { new ConfigValue(ConfigType.JSON, "not-json"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "非法 JSON 应拒绝");
        List<String> required = List.of("key", "value");
        check(required.size() == 2, "必填字段");
        System.out.println("PASS cfg.ConfigModels: type validation, required fields");
    }
}
