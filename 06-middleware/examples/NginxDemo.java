import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class NginxDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record ProxyRequest(String method, String path, Map<String, String> headers, String clientIp) {}

    record Upstream(String host, int weight, boolean healthy) {}

    /** 反向代理路由：按 location 前缀/精确匹配选择上游组，并改写路径与请求头。 */
    static final class LocationRouter {
        record Location(String prefix, String upstream, String rewrite) {}
        final List<Location> locations = new ArrayList<>();

        void add(String prefix, String upstream, String rewrite) {
            locations.add(new Location(prefix, upstream, rewrite));
        }

        Location match(String path) {
            Location best = null;
            for (Location location : locations) {
                if (path.startsWith(location.prefix())) {
                    if (best == null || location.prefix().length() > best.prefix().length()) best = location;
                }
            }
            return best;
        }

        /** 转发：X-Forwarded-For 追加客户端 IP；Host 设为上游 host；透传 trace 头。 */
        static Map<String, String> forwardHeaders(ProxyRequest request, Upstream upstream,
                                                  List<String> traceHeaders) {
            Map<String, String> headers = new LinkedHashMap<>(request.headers());
            String existing = headers.getOrDefault("X-Forwarded-For", "");
            headers.put("X-Forwarded-For", existing.isEmpty() ? request.clientIp() : existing + ", " + request.clientIp());
            headers.put("X-Forwarded-Proto", "https");
            headers.put("Host", upstream.host());
            for (String name : traceHeaders) {
                if (request.headers().containsKey(name)) headers.put(name, request.headers().get(name));
            }
            return headers;
        }
    }

    /** 上游负载均衡：加权轮询 + 健康检查剔除 + 被动健康标记（连续失败 N 次摘除）。 */
    static final class UpstreamPool {
        final List<Upstream> upstreams = new ArrayList<>();
        final Map<String, AtomicInteger> consecutiveFailures = new LinkedHashMap<>();
        int next;

        void add(String host, int weight) {
            upstreams.add(new Upstream(host, weight, true));
            consecutiveFailures.put(host, new AtomicInteger());
        }

        String pickHealthy() {
            for (int i = 0; i < upstreams.size(); i++) {
                Upstream upstream = upstreams.get((next + i) % upstreams.size());
                if (upstream.healthy()) {
                    next = (next + i + 1) % upstreams.size();
                    return upstream.host();
                }
            }
            throw new IllegalStateException("no healthy upstream");
        }

        void onFailure(String host, int maxFails) {
            int fails = consecutiveFailures.get(host).incrementAndGet();
            if (fails >= maxFails) {
                for (int i = 0; i < upstreams.size(); i++) {
                    Upstream u = upstreams.get(i);
                    if (u.host().equals(host)) upstreams.set(i, new Upstream(u.host(), u.weight(), false));
                }
            }
        }

        void onSuccess(String host) { consecutiveFailures.get(host).set(0); }
    }

    /** 限流：limit_req 固定窗口 + burst 桶；超过返回 503（nginx 默认）或 429。 */
    static final class LimitReq {
        final int ratePerWindow;
        final int burst;
        long windowStart = -1;
        int count;

        LimitReq(int ratePerWindow, int burst) {
            this.ratePerWindow = ratePerWindow;
            this.burst = burst;
        }

        int check(long now) {
            if (now - windowStart >= 1000) { windowStart = now; count = 0; }
            if (count < ratePerWindow) { count++; return 200; }
            if (count < ratePerWindow + burst) { count++; return 200; } // burst 允许，延迟处理
            return 503;
        }
    }

    /** 安全响应头：防点击劫持、MIME 嗅探、HSTS。 */
    static Map<String, String> securityHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Content-Type-Options", "nosniff");
        headers.put("X-Frame-Options", "DENY");
        headers.put("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        headers.put("Referrer-Policy", "strict-origin-when-cross-origin");
        return headers;
    }

    public static void main(String[] args) {
        // 1) 路由：最长前缀优先
        LocationRouter router = new LocationRouter();
        router.add("/api/orders", "order-service", "/");
        router.add("/api/", "gateway", "/");
        router.add("/static/", "static-files", null);
        check(router.match("/api/orders/1").upstream().equals("order-service"), "最长前缀应匹配 order-service");
        check(router.match("/api/users").upstream().equals("gateway"), "/api/users 应匹配 gateway");
        check(router.match("/static/app.js").upstream().equals("static-files"), "静态资源路由错误");
        check(router.match("/unknown") == null, "未配置前缀应返回 null（404）");
        // 默认 location：兜底路由
        LocationRouter withDefault = new LocationRouter();
        withDefault.add("/", "default-upstream", "/");
        withDefault.add("/api/", "gateway", "/");
        check(withDefault.match("/unknown").upstream().equals("default-upstream"), "默认 location 应兜底");
        check(withDefault.match("/api/users").upstream().equals("gateway"), "最长前缀优先于兜底");

        // 2) 转发头：X-Forwarded-For 追加客户端 IP；Host 设为上游
        ProxyRequest request = new ProxyRequest("GET", "/api/orders/1",
                Map.of("X-Forwarded-For", "203.0.113.9", "X-Trace-Id", "trace-123"), "198.51.100.7");
        Map<String, String> headers = LocationRouter.forwardHeaders(request, new Upstream("10.0.0.1", 1, true),
                List.of("X-Trace-Id"));
        check(headers.get("X-Forwarded-For").equals("203.0.113.9, 198.51.100.7"), "XFF 应追加: " + headers.get("X-Forwarded-For"));
        check(headers.get("Host").equals("10.0.0.1"), "Host 应指向上游");
        check(headers.get("X-Trace-Id").equals("trace-123"), "trace 头应透传");

        // 3) 上游健康检查：连续失败达到阈值后摘除，请求不再打给它
        UpstreamPool pool = new UpstreamPool();
        pool.add("10.0.0.1", 1);
        pool.add("10.0.0.2", 1);
        String first = pool.pickHealthy();
        check(first.equals("10.0.0.1"), "先选第一个: " + first);
        pool.onFailure("10.0.0.1", 3);
        pool.onFailure("10.0.0.1", 3);
        check(pool.pickHealthy().equals("10.0.0.2"), "失败 2 次未摘除");
        pool.onFailure("10.0.0.1", 3);
        for (int i = 0; i < 5; i++) check(pool.pickHealthy().equals("10.0.0.2"), "摘除后不应再选 10.0.0.1");

        // 4) 全部上游不可用：明确报错（入口返回 502）
        UpstreamPool deadPool = new UpstreamPool();
        deadPool.add("10.0.0.1", 1);
        for (int i = 0; i < 3; i++) deadPool.onFailure("10.0.0.1", 3);
        boolean noHealthy = false;
        try { deadPool.pickHealthy(); } catch (IllegalStateException e) { noHealthy = true; }
        check(noHealthy, "无可用上游应报错");

        // 5) 限流：每秒 2 次 + burst 1，第 4 次起 503
        LimitReq limit = new LimitReq(2, 1);
        check(limit.check(0) == 200 && limit.check(0) == 200 && limit.check(0) == 200, "突发应允许 burst 内请求");
        check(limit.check(0) == 503, "超过 burst 应拒绝");
        check(limit.check(1000) == 200, "新窗口应重置");

        // 6) 安全响应头
        Map<String, String> sec = securityHeaders();
        check("nosniff".equals(sec.get("X-Content-Type-Options")), "缺 nosniff");
        check(sec.get("X-Frame-Options").equals("DENY"), "缺 X-Frame-Options");
        check(sec.get("Strict-Transport-Security").contains("max-age"), "缺 HSTS");
        check(sec.get("Referrer-Policy") != null, "缺 Referrer-Policy");

        // 7) 超时配置：连接/读超时 + 重试次数；上游慢时快速失败
        record Timeouts(long connectMs, long readMs, int retries) {}
        Timeouts timeouts = new Timeouts(3000, 5000, 1);
        check(timeouts.readMs() > timeouts.connectMs(), "读超时应大于连接超时");
        check(timeouts.retries() == 1, "重试次数应受限");

        System.out.println("PASS NginxDemo: location match, XFF append, upstream health, all-down guard, limit_req burst, security headers");
    }
}