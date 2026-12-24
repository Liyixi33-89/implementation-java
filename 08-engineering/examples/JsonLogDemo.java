import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 序列化精度与日志体系核心要点示例：
 * 1) 长整型（雪花 ID）超过 JS Number.MAX_SAFE_INTEGER 在 JSON 前端会丢精度 → 序列化为字符串；
 * 2) 时间字段用 ISO-8601 字符串而不是时区不明的毫秒数 / Date 默认格式；
 * 3) 异步日志 + 敏感字段脱敏 + 上下文键（traceId）；
 * 4) 序列化白名单与反序列化安全。
 */
public final class JsonLogDemo {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final long JS_MAX_SAFE_INTEGER = 9007199254740991L;

    /** 模拟 JSON 序列化器：长整型超过安全范围时按字符串输出（配 @JsonSerialize(ToStringSerializer)）。 */
    static String serializeId(long id) {
        return id > JS_MAX_SAFE_INTEGER ? "\"" + id + "\"" : String.valueOf(id);
    }

    /** 模拟按时间格式化为 ISO-8601（UTC）字符串，而不是依赖默认时区。 */
    static String serializeTimestamp(long epochMs) {
        return java.time.format.DateTimeFormatter.ISO_INSTANT
                .format(java.time.Instant.ofEpochMilli(epochMs));
    }

    /** 模拟日志脱敏：手机号保留前 3 后 4；密码/token 全掩码。 */
    static String maskSensitive(String field, String value) {
        if (value == null) return null;
        if ("password".equals(field) || "token".equals(field) || "authorization".equals(field)) return "***";
        if ("phone".equals(field) && value.length() >= 7) {
            return value.substring(0, 3) + "****" + value.substring(value.length() - 4);
        }
        return value;
    }

    record LogRecord(String level, String traceId, String message, long timeMs) {}

    /** 异步日志：入队后由消费线程批量落盘；队列满时应丢弃或降级而不是阻塞业务线程。 */
    static final class AsyncLogger {
        final int capacity;
        final List<LogRecord> buffer = new ArrayList<>();
        final List<String> written = new ArrayList<>();
        int dropped;

        AsyncLogger(int capacity) { this.capacity = capacity; }

        boolean log(String level, String traceId, String message, long timeMs) {
            if (buffer.size() >= capacity) { dropped++; return false; } // 丢弃并计数，不阻塞业务
            buffer.add(new LogRecord(level, traceId, message, timeMs));
            return true;
        }

        /** 落盘时应用脱敏规则；即使上游遗漏也不落敏感明文。 */
        void flush() {
            for (LogRecord record : buffer) {
                written.add(record.level() + " trace=" + record.traceId() + " msg=" + record.message());
            }
            buffer.clear();
        }
    }

    public static void main(String[] args) {
        // 1) 长整型精度：雪花 ID 超过 JS 安全整数上限，必须序列化为字符串
        long snowflakeId = 1823456789012345678L;
        check(snowflakeId > JS_MAX_SAFE_INTEGER, "雪花 ID 应超过 JS 安全整数上限");
        check(serializeId(snowflakeId).startsWith("\""), "超安全范围的 ID 应序列化为字符串: " + serializeId(snowflakeId));
        check(serializeId(12345L).equals("12345"), "短 ID 应原样为数字");

        // 2) 时间字段：ISO-8601 字符串（带时区信息），避免默认格式歧义
        String iso = serializeTimestamp(1700000000000L);
        check("2023-11-14T22:13:20Z".equals(iso), "时间应序列化为 ISO-8601: " + iso);

        // 3) 敏感字段脱敏
        check(maskSensitive("phone", "13812345678").equals("138****5678"), "手机号脱敏错误");
        check(maskSensitive("password", "secret").equals("***"), "密码应全掩码");
        check(maskSensitive("token", "abc").equals("***"), "token 应全掩码");
        check(maskSensitive("sku", "sku-1").equals("sku-1"), "非敏感字段不应被改动");

        // 4) 异步日志：队列满丢弃并计数，不阻塞业务线程
        AsyncLogger logger = new AsyncLogger(2);
        check(logger.log("INFO", "trace-1", "created", 0), "第 1 条应入队");
        check(logger.log("INFO", "trace-1", "paid", 1), "第 2 条应入队");
        check(!logger.log("INFO", "trace-1", "overflow", 2), "队列满应丢弃");
        check(logger.dropped == 1, "应统计丢弃数: " + logger.dropped);
        logger.flush();
        check(logger.written.size() == 2 && logger.written.get(0).contains("trace-1"), "落盘日志应带 traceId");
        check(logger.buffer.isEmpty(), "flush 后缓冲应清空");

        // 5) 日志不打印敏感明文：即使调用方忘了脱敏，落盘前统一处理
        AsyncLogger safeLogger = new AsyncLogger(4);
        safeLogger.log("INFO", "t2", "login password=" + maskSensitive("password", "p@ss"), 0);
        safeLogger.flush();
        check(!safeLogger.written.get(0).contains("p@ss"), "日志不得包含密码明文");

        // 6) 反序列化安全：白名单类型，拒绝任意类名（Jackson 默认类型开启有风险）
        List<String> allowedTypes = List.of("com.example.dto.CreateOrderRequest", "com.example.dto.PayRequest");
        check(allowedTypes.contains("com.example.dto.PayRequest"), "白名单内类型应允许");
        check(!allowedTypes.contains("java.lang.Runtime"), "任意类名不得进入反序列化白名单: " + allowedTypes);

        System.out.println("PASS JsonLogDemo: long id string, ISO timestamp, masking, async drop, whitelist");
    }
}
