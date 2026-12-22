import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class ObservabilityDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Span(String traceId, String spanId, String parentSpanId, String name, long startMs, long endMs) {
        long durationMs() { return endMs - startMs; }
    }

    record LogEntry(String traceId, String level, String message, long timeMs) {}

    /** 简化链路采集：一次请求的 traceId 贯穿所有 span，形成父子关系。 */
    static final class Tracer {
        final List<Span> spans = new ArrayList<>();
        final List<LogEntry> logs = new ArrayList<>();
        final String traceId;
        int spanSeq;

        Tracer(String traceId) { this.traceId = traceId; }

        String startSpan(String name, String parent, long startMs) {
            String spanId = "s" + (++spanSeq);
            spans.add(new Span(traceId, spanId, parent, name, startMs, startMs));
            return spanId;
        }

        void endSpan(String spanId, long endMs) {
            for (int i = 0; i < spans.size(); i++) {
                Span s = spans.get(i);
                if (s.spanId().equals(spanId)) spans.set(i, new Span(s.traceId(), s.spanId(), s.parentSpanId(),
                        s.name(), s.startMs(), endMs));
            }
        }

        void log(String level, String message, long timeMs) {
            logs.add(new LogEntry(traceId, level, message, timeMs));
        }
    }

    /** 指标：计数、计时（P95/P99）、错误率。 */
    static final class Metrics {
        final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();
        final Map<String, List<Long>> timings = new ConcurrentHashMap<>();
        final Map<String, AtomicInteger> errors = new ConcurrentHashMap<>();

        void increment(String name) { counters.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet(); }
        void error(String name) { errors.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet(); }
        void record(String name, long ms) { timings.computeIfAbsent(name, k -> new ArrayList<>()).add(ms); }

        double percentile(String name, double p) {
            List<Long> values = new ArrayList<>(timings.getOrDefault(name, List.of()));
            if (values.isEmpty()) return 0;
            values.sort(Comparator.naturalOrder());
            int index = (int) Math.ceil(p / 100.0 * values.size()) - 1;
            return values.get(Math.max(0, Math.min(index, values.size() - 1)));
        }

        double errorRate(String name) {
            int total = counters.getOrDefault(name, new AtomicInteger()).get();
            if (total == 0) return 0;
            return (double) errors.getOrDefault(name, new AtomicInteger()).get() / total;
        }
    }

    /** 告警规则：错误率 > 5% 或 P99 > 500ms 触发。 */
    static List<String> evaluateAlerts(Metrics metrics, String name) {
        List<String> alerts = new ArrayList<>();
        double rate = metrics.errorRate(name);
        if (rate > 0.05) alerts.add("ALERT_HIGH_ERROR_RATE " + name + " rate=" + String.format("%.2f", rate));
        double p99 = metrics.percentile(name, 99);
        if (p99 > 500) alerts.add("ALERT_SLOW_P99 " + name + " p99=" + p99 + "ms");
        return alerts;
    }

    public static void main(String[] args) {
        // 1) traceId 贯穿：一个请求的 span 都能按 traceId 找回
        Tracer tracer = new Tracer("trace-abc");
        String root = tracer.startSpan("http:POST /orders", null, 0);
        String db = tracer.startSpan("db:insert orders", root, 10);
        tracer.endSpan(db, 40);
        String mq = tracer.startSpan("mq:publish", root, 45);
        tracer.endSpan(mq, 70);
        tracer.endSpan(root, 100);
        tracer.log("INFO", "order created", 100);

        check(tracer.spans.size() == 3, "应有 3 个 span");
        check(tracer.spans.stream().allMatch(s -> s.traceId().equals("trace-abc")), "所有 span 共享 traceId");
        Span rootSpan = tracer.spans.get(0);
        check(rootSpan.durationMs() == 100, "根 span 耗时错误: " + rootSpan.durationMs());
        check(tracer.spans.get(1).parentSpanId().equals(root), "db span 父节点应为 root");
        check(tracer.spans.get(2).parentSpanId().equals(root), "mq span 父节点应为 root");
        check(tracer.logs.get(0).traceId().equals("trace-abc"), "日志应带 traceId");

        // 2) 按 traceId 过滤日志：一个请求的所有日志能串起来
        Tracer other = new Tracer("trace-xyz");
        other.log("INFO", "other request", 200);
        List<LogEntry> allLogs = new ArrayList<>(tracer.logs);
        allLogs.addAll(other.logs);
        long traceLogs = allLogs.stream().filter(l -> l.traceId().equals("trace-abc")).count();
        check(traceLogs == 1, "按 traceId 过滤应只取到该请求日志: " + traceLogs);

        // 3) 指标：计数与错误率
        Metrics metrics = new Metrics();
        for (int i = 0; i < 100; i++) {
            metrics.increment("orders");
            if (i < 8) metrics.error("orders");
            metrics.record("orders", i < 90 ? 10 : 900); // 10% 慢请求
        }
        check(metrics.counters.get("orders").get() == 100, "计数错误");
        check(Math.abs(metrics.errorRate("orders") - 0.08) < 1e-9, "错误率错误: " + metrics.errorRate("orders"));

        // 4) 分位：90 个 10ms，10 个 900ms → P95 应为 900（第 95 个）
        check(metrics.percentile("orders", 95) == 900, "P95 错误: " + metrics.percentile("orders", 95));
        check(metrics.percentile("orders", 50) == 10, "P50 错误: " + metrics.percentile("orders", 50));

        // 5) 告警：错误率 > 5% 且 P99 > 500ms 都应触发
        List<String> alerts = evaluateAlerts(metrics, "orders");
        check(alerts.size() == 2, "应触发两条告警: " + alerts);
        check(alerts.stream().anyMatch(a -> a.startsWith("ALERT_HIGH_ERROR_RATE")), "应告警错误率");
        check(alerts.stream().anyMatch(a -> a.startsWith("ALERT_SLOW_P99")), "应告警 P99");

        // 6) 健康系统：不触发告警
        Metrics healthy = new Metrics();
        for (int i = 0; i < 100; i++) {
            healthy.increment("orders");
            healthy.record("orders", 20);
        }
        check(evaluateAlerts(healthy, "orders").isEmpty(), "健康系统不应告警");

        // 7) 空指标：不除零、不告警
        Metrics empty = new Metrics();
        check(empty.errorRate("none") == 0 && empty.percentile("none", 99) == 0, "空指标应返回 0");
        check(evaluateAlerts(empty, "none").isEmpty(), "空指标不应告警");

        // 8) 慢请求定位：duration 最大的 span 即瓶颈
        Span slowest = tracer.spans.stream().max(Comparator.comparingLong(Span::durationMs)).orElseThrow();
        check(slowest.name().startsWith("http:"), "根 span 应是总耗时最长");

        System.out.println("PASS ObservabilityDemo: traceId span tree, log correlation, P95/P99, error rate, alerts");
    }
}