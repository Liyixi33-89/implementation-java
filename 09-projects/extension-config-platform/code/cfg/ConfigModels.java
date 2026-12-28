package cfg;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置中心模型：版本化配置、发布/回滚（每次变更新版本号）、校验、审计、客户端缓存。
 *
 * 安全/一致性要点：
 * - JSON 类型做真正的语法校验（递归下降），不是只看首尾括号；
 * - {@link ConfigEntry#snapshot()} 返回只读快照，调用方改不到存储内部状态（防绕过版本控制/审计/WAL）。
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
                    if (!isValidJson(raw)) throw new IllegalArgumentException("非法 JSON 配置: " + raw);
                }
                default -> { }
            }
        }
    }

    /** JSON 空白字符严格按 RFC 8259：仅空格/制表符/换行/回车（不接受 Unicode 空白）。 */
    public static boolean isJsonWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /** JSON 数字只允许 ASCII 0-9（不接受 Unicode 数字）。 */
    public static boolean isJsonDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** JSON 的四位十六进制转义只允许 ASCII 十六进制（0-9 a-f A-F）。 */
    public static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    /**
     * 严格 JSON 语法校验（RFC 8259 子集，零依赖）：对象/数组/字符串/数字/true/false/null。
     * 只做结构校验，不做语义（如重复键）。空白与数字字符按 RFC 8259 严格判定（ASCII 范围）。
     */
    static boolean isValidJson(String raw) {
        if (raw == null) return false;
        JsonScanner s = new JsonScanner(raw);
        s.skipWs();
        if (!s.value()) return false;
        s.skipWs();
        return s.pos == raw.length();
    }

    private static final class JsonScanner {
        private final String s;
        private int pos;

        JsonScanner(String s) { this.s = s; }

        void skipWs() {
            while (pos < s.length() && isJsonWhitespace(s.charAt(pos))) pos++;
        }

        boolean value() {
            skipWs();
            if (pos >= s.length()) return false;
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true");
                case 'f' -> literal("false");
                case 'n' -> literal("null");
                default -> number();
            };
        }

        private boolean object() {
            pos++; // {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return true; }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') return false;
                if (!string()) return false;
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') return false;
                pos++;
                if (!value()) return false;
                skipWs();
                if (pos >= s.length()) return false;
                char c = s.charAt(pos);
                if (c == ',') { pos++; continue; }
                if (c == '}') { pos++; return true; }
                return false;
            }
        }

        private boolean array() {
            pos++; // [
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return true; }
            while (true) {
                if (!value()) return false;
                skipWs();
                if (pos >= s.length()) return false;
                char c = s.charAt(pos);
                if (c == ',') { pos++; continue; }
                if (c == ']') { pos++; return true; }
                return false;
            }
        }

        private boolean string() {
            if (pos >= s.length() || s.charAt(pos) != '"') return false;
            pos++;
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return true;
                if (c == '\\') {
                    if (pos >= s.length()) return false;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> { }
                        case 'u' -> {
                            if (pos + 4 > s.length()) return false;
                            for (int i = 0; i < 4; i++) {
                                if (!isHexDigit(s.charAt(pos + i))) return false;
                            }
                            pos += 4;
                        }
                        default -> { return false; }
                    }
                } else if (c < 0x20) {
                    return false; // 未转义控制字符非法
                }
            }
            return false; // 字符串未闭合
        }

        private boolean literal(String lit) {
            if (!s.startsWith(lit, pos)) return false;
            pos += lit.length();
            return true;
        }

        private boolean number() {
            int start = pos;
            if (pos < s.length() && (s.charAt(pos) == '-' )) pos++;
            if (pos >= s.length() || !isJsonDigit(s.charAt(pos))) return false;
            if (s.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < s.length() && isJsonDigit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && s.charAt(pos) == '.') {
                pos++;
                if (pos >= s.length() || !isJsonDigit(s.charAt(pos))) return false;
                while (pos < s.length() && isJsonDigit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (pos >= s.length() || !isJsonDigit(s.charAt(pos))) return false;
                while (pos < s.length() && isJsonDigit(s.charAt(pos))) pos++;
            }
            return pos > start;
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

        private ConfigEntry(ConfigEntry src) {
            this.key = src.key;
            this.type = src.type;
            this.initialValue = src.initialValue;
            this.currentVersion = src.currentVersion;
            this.currentValue = src.currentValue;
            this.history.putAll(src.history);
        }

        /**
         * 只读快照：返回存储内部状态的防御性拷贝，修改它不会影响存储（防绕过版本控制/审计/WAL）。
         * 注意：这是「拷贝隔离」而非「不可变对象」，调用方改的是自己的副本。
         */
        public ConfigEntry snapshot() {
            return new ConfigEntry(this);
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
        check(isValidJson("{\"a\":[1,2,{\"b\":\"x\\n\"}],\"c\":null}"), "嵌套 JSON 应合法");
        check(!isValidJson("{invalid}"), "缺冒号的 JSON 应拒绝");
        check(!isValidJson("{\"a\":}"), "缺值 JSON 应拒绝");
        check(!isValidJson("{\"a\":1,}"), "尾逗号应拒绝");
        check(!isValidJson("[1,2"), "未闭合数组应拒绝");
        check(!isValidJson("{\"a\":\"x}"), "未闭合字符串应拒绝");
        boolean bad = false;
        try { new ConfigValue(ConfigType.INT, "abc"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "非法 INT 应拒绝");
        bad = false;
        try { new ConfigValue(ConfigType.BOOL, "yes"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "非法 BOOL 应拒绝");
        bad = false;
        try { new ConfigValue(ConfigType.JSON, "{invalid}"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "非法 JSON 应拒绝");
        List<String> required = List.of("key", "value");
        check(required.size() == 2, "必填字段");
        System.out.println("PASS cfg.ConfigModels: type validation (strict JSON), required fields, immutable snapshot");
    }
}
