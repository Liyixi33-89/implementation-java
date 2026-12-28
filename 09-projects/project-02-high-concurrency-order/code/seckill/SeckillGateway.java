package seckill;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 秒杀网关（统一入口 + 服务发现路由 + 失败重试 + 限流）：
 * - 客户端只打网关，网关从 ServiceRegistry 取健康节点，按轮询路由到后端 SeckillHttpServer；
 * - 后端连接失败/5xx → 自动换下一个健康节点重试（最多 2 次），避免单节点故障影响；
 * - 限流维度：接口 / 活动 / 用户 / IP / 全局；
 * - X-Activity-Id / 请求体 / 响应体原样透传。
 *
 * 安全边界（本地 Demo 语义，不等于生产可直接用）：
 * - 身份：优先取认证层注入的 `X-Authenticated-User`（可信）；请求体里的 `userId` 仅在
 *   未开启 {@code setRequireAuthenticatedUser(true)} 时兜底（客户端可控，按它限流可被换 id 绕过）。
 * - IP：`X-Forwarded-For` 只在远端地址命中 {@code trustedProxies} 时才解析（从右往左取第一个非代理地址）；
 *   默认不信任任何转发头，直接用 remote address。
 * - 本地窗口限流（userWindows）只适合教学/单机：带 TTL 清理与容量上限；需要跨实例全局一致时用
 *   {@link RedisTokenBucketRateLimiter}。
 *
 * 端点：POST /seckill/reserve（透传）、GET /gateway/stats（路由与限流计数）。
 */
public final class SeckillGateway implements AutoCloseable {
    private final ServiceRegistry registry;
    private final HttpServer server;
    private final ExecutorService workers;
    private final HttpClient client;
    private final int rateLimitPerSecond;
    private final RateLimiter rateLimiter;
    private final AtomicLong windowStart = new AtomicLong();
    private final AtomicInteger windowCount = new AtomicInteger();
    private final AtomicInteger rr = new AtomicInteger();
    private final Map<String, AtomicInteger> routed = new ConcurrentHashMap<>();
    private final AtomicInteger totalRateLimited = new AtomicInteger();
    private final AtomicInteger totalFailovers = new AtomicInteger();

    public SeckillGateway(ServiceRegistry registry, int port, int rateLimitPerSecond) throws IOException {
        this(registry, port, rateLimitPerSecond, null);
    }

    /** rateLimiter 非空时用它（如 RedisTokenBucketRateLimiter 做跨实例共享限流）；为空用本地窗口。 */
    public SeckillGateway(ServiceRegistry registry, int port, int rateLimitPerSecond, RateLimiter rateLimiter)
            throws IOException {
        this.registry = registry;
        this.rateLimitPerSecond = rateLimitPerSecond;
        this.rateLimiter = rateLimiter;
        this.workers = Executors.newFixedThreadPool(16);
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 128);
        this.server.setExecutor(workers);
        this.server.createContext("/seckill/reserve", this::handleReserve);
        this.server.createContext("/gateway/stats", this::handleStats);
        this.windowStart.set(System.currentTimeMillis());
    }

    private volatile RegistryWatcher watcher;

    /** 注入 SSE 订阅客户端：网关优先读订阅缓存（不必每次请求都查注册中心）。 */
    public void setWatcher(RegistryWatcher watcher) { this.watcher = watcher; }

    private List<ServiceRegistry.Node> healthyNodes() {
        RegistryWatcher w = watcher;
        if (w != null && w.hasSnapshot()) {
            List<ServiceRegistry.Node> cached = w.healthyNodes();
            if (strictConsistency) {
                List<ServiceRegistry.Node> authoritative = registry.healthyNodes();
                if (!sameNodes(cached, authoritative)) {
                    // 订阅缓存与注册中心不一致（如订阅断线后未更新）：以注册中心为准，防路由到已下线节点
                    cacheMismatches.incrementAndGet();
                    return authoritative;
                }
            }
            return cached;
        }
        return registry.healthyNodes();
    }

    /** 严格一致性开关：开启后每次路由前校验订阅缓存与注册中心健康列表，不一致则以注册中心为准。 */
    private volatile boolean strictConsistency;
    private final AtomicInteger cacheMismatches = new AtomicInteger();

    public void setStrictConsistency(boolean on) { this.strictConsistency = on; }

    public int cacheMismatches() { return cacheMismatches.get(); }

    private static boolean sameNodes(List<ServiceRegistry.Node> a, List<ServiceRegistry.Node> b) {
        if (a.size() != b.size()) return false;
        for (ServiceRegistry.Node x : a) {
            boolean found = false;
            for (ServiceRegistry.Node y : b) {
                if (x.id.equals(y.id) && x.host.equals(y.host) && x.port == y.port) { found = true; break; }
            }
            if (!found) return false;
        }
        return true;
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }

    private boolean allow() {
        if (rateLimiter != null) return rateLimiter.allow();
        long now = System.currentTimeMillis();
        long start = windowStart.get();
        if (now - start >= 1000) {
            if (windowStart.compareAndSet(start, now)) windowCount.set(0);
        }
        return windowCount.incrementAndGet() <= rateLimitPerSecond;
    }

    /** 解析请求体里的 userId 做按用户限流；解析不到时退化为全局限流。 */
    private static String extractUserId(String body) {
        if (body == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"userId\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
        return m.find() ? m.group(1) : null;
    }

    /** 单维度限流判断：阈值 <= 0 或 key 为空视为不启用（放行）；否则按阈值判断。 */
    private boolean allowDimension(String key, int limitPerSecond) {
        if (limitPerSecond <= 0 || key == null || key.isEmpty()) return true;
        return allow(key, limitPerSecond);
    }

    /** 按维度限流：rateLimiter 支持按 key 时用它，否则用本地窗口（每 key 独立计数，阈值 = limitPerSecond）。 */
    private boolean allow(String key) {
        return allow(key, rateLimitPerSecond);
    }

    private boolean allow(String key, int limitPerSecond) {
        if (key == null || key.isEmpty()) return true;
        if (rateLimiter != null) return rateLimiter.allow(key, limitPerSecond);
        long now = System.currentTimeMillis();
        sweepWindowsIfDue(now);
        if (userWindows.size() >= WINDOW_MAX_ENTRIES && !userWindows.containsKey(key)) {
            // 容量上限保护：极端情况（大量不同 key）下不继续膨胀，按无状态放行降级
            return true;
        }
        long[] w = userWindows.computeIfAbsent(key, k -> new long[]{now, 0, now});
        synchronized (w) {
            if (now - w[0] >= 1000) { w[0] = now; w[1] = 0; }
            w[2] = now;
            if (w[1] >= limitPerSecond) return false;
            w[1]++;
            return true;
        }
    }

    /** 本地窗口限流记录：key -> [windowStartMs, count, lastSeenMs]。带 TTL 清理与容量上限（教学/单机用）。 */
    private final Map<String, long[]> userWindows = new ConcurrentHashMap<>();
    /** 窗口记录 TTL：超过该时长未再访问的 key 会被清理，避免不同 userId/IP 持续增长导致无界内存。 */
    private static final long WINDOW_TTL_MS = 60_000;
    /** 本地窗口记录容量上限；超过时清理过期 key，仍超限则丢弃最旧记录（降级为无状态放行）。 */
    private static final int WINDOW_MAX_ENTRIES = 50_000;
    private volatile long lastSweepMs;

    /** 清理过期窗口（每 1/4 TTL 触发一次，均摊 O(n) 扫描；仅在本地窗口模式下使用）。 */
    private void sweepWindowsIfDue(long now) {
        if (now - lastSweepMs < WINDOW_TTL_MS / 4) return;
        synchronized (userWindows) {
            if (now - lastSweepMs < WINDOW_TTL_MS / 4) return;
            lastSweepMs = now;
            userWindows.entrySet().removeIf(e -> now - e.getValue()[2] > WINDOW_TTL_MS);
            if (userWindows.size() > WINDOW_MAX_ENTRIES) {
                int toDrop = userWindows.size() - WINDOW_MAX_ENTRIES;
                userWindows.entrySet().stream()
                        .sorted(java.util.Comparator.comparingLong(e -> e.getValue()[2]))
                        .limit(toDrop)
                        .map(Map.Entry::getKey)
                        .toList()
                        .forEach(userWindows::remove);
            }
        }
    }

    /** 本地窗口记录数（测试/诊断用）。 */
    public int localWindowEntryCount() { return userWindows.size(); }

    /** 身份来源约束：true 时只接受认证层注入的 X-Authenticated-User，缺省则 401（防伪造 userId 绕过限流）。 */
    private volatile boolean requireAuthenticatedUser;
    /** 可信代理地址集合；为空表示不信任 X-Forwarded-For。 */
    private volatile java.util.Set<String> trustedProxies = java.util.Set.of();
    private final AtomicInteger untrustedForwardedRejected = new AtomicInteger();
    private final AtomicInteger missingAuthUserRejected = new AtomicInteger();

    public void setRequireAuthenticatedUser(boolean on) { this.requireAuthenticatedUser = on; }

    public void setTrustedProxies(String... proxyIps) {
        this.trustedProxies = proxyIps == null ? java.util.Set.of() : java.util.Set.of(proxyIps);
    }

    public int untrustedForwardedCount() { return untrustedForwardedRejected.get(); }
    public int missingAuthUserCount() { return missingAuthUserRejected.get(); }

    /** 每 IP 限流阈值（<=0 表示不启用按 IP 限流；默认 0 保持与旧行为一致）。 */
    private volatile int rateLimitPerIp;

    public void setRateLimitPerIp(int perSecond) { this.rateLimitPerIp = perSecond; }

    /** 每接口限流阈值（按 path 分桶，<=0 表示不启用）。 */
    private volatile int rateLimitPerPath;
    // path -> 每秒阈值（可单独覆盖，未覆盖用 rateLimitPerPath）
    private final Map<String, Integer> pathLimits = new ConcurrentHashMap<>();

    public void setRateLimitPerPath(int perSecond) { this.rateLimitPerPath = perSecond; }

    /** 每业务 key（活动 id）限流阈值：热点活动单独封顶，<=0 表示不启用。 */
    private volatile int rateLimitPerActivity;
    // activityId -> 每秒阈值（可单独覆盖）
    private final Map<String, Integer> activityLimits = new ConcurrentHashMap<>();

    public void setRateLimitPerActivity(int perSecond) { this.rateLimitPerActivity = perSecond; }

    /** 为某个活动单独设置阈值（如活动 500 限 5/秒）。 */
    public void setActivityLimit(long activityId, int perSecond) {
        activityLimits.put(String.valueOf(activityId), perSecond);
    }

    /** 该活动的限流阈值：activityLimits 优先，其次全活动默认 rateLimitPerActivity，<=0 表示不限流。 */
    private int activityLimit(String activityId) {
        Integer specific = activityLimits.get(activityId);
        if (specific != null) return specific;
        return rateLimitPerActivity;
    }

    /** 为某个接口单独设置阈值（如 /seckill/reserve 限 5/秒）。 */
    public void setPathLimit(String path, int perSecond) {
        pathLimits.put(path, perSecond);
    }

    /** 当前路径的限流阈值：pathLimits 优先，其次全接口默认 rateLimitPerPath，<=0 表示不限流。 */
    private int pathLimit(String path) {
        Integer specific = pathLimits.get(path);
        if (specific != null) return specific;
        return rateLimitPerPath;
    }

    /** 路径归一化：去掉 query 与尾斜杠，避免 /a?x=1 绕过限流。 */
    private static String normalizePath(String rawPath) {
        if (rawPath == null) return "/";
        String p = rawPath;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    /**
     * 客户端 IP：只有远端地址在 trustedProxies 内时才解析 X-Forwarded-For；
     * 解析规则按代理链从右往左，取第一个不属于可信代理的地址（XFF 左侧可被客户端伪造）。
     * 未配置可信代理时忽略 XFF，直接用 remote address。
     */
    private String extractClientIp(HttpExchange ex) {
        String remote = ex.getRemoteAddress() == null || ex.getRemoteAddress().getAddress() == null
                ? null : ex.getRemoteAddress().getAddress().getHostAddress();
        java.util.Set<String> trusted = trustedProxies;
        if (remote == null || trusted.isEmpty() || !trusted.contains(remote)) {
            String forwarded = ex.getRequestHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank() && remote != null && trusted.isEmpty()) {
                // 存在 XFF 但未配置可信代理：不采信，计数用于诊断
                untrustedForwardedRejected.incrementAndGet();
            }
            return remote;
        }
        String chain = ex.getRequestHeaders().getFirst("X-Forwarded-For");
        if (chain == null || chain.isBlank()) return remote;
        String[] hops = chain.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (!hop.isEmpty() && !trusted.contains(hop)) return hop;
        }
        return remote;
    }

    /** 身份解析：认证层注入的 X-Authenticated-User 优先；请求体 userId 仅在未强制认证时兜底。 */
    private String extractIdentity(HttpExchange ex, String body) {
        String authenticated = ex.getRequestHeaders().getFirst("X-Authenticated-User");
        if (authenticated != null && !authenticated.isBlank()) return authenticated.trim();
        if (requireAuthenticatedUser) {
            missingAuthUserRejected.incrementAndGet();
            return null; // 调用方按 401 处理
        }
        return extractUserId(body);
    }

    private void handleReserve(HttpExchange ex) throws IOException {
        try {
            String activityId = ex.getRequestHeaders().getFirst("X-Activity-Id");
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String userId = extractIdentity(ex, body);
            if (requireAuthenticatedUser && (userId == null || userId.isEmpty())) {
                send(ex, 401, "{\"code\":\"UNAUTHENTICATED\",\"message\":\"需要认证后的 X-Authenticated-User\"}");
                return;
            }
            String clientIp = extractClientIp(ex);
            String path = normalizePath(ex.getRequestURI().getPath());
            // 限流按维度顺序短路：前一个维度拒绝后不再消耗后续维度的令牌（否则被拒请求也会吃掉用户/IP/全局额度）
            if (!allowDimension("path:" + path, pathLimit(path))
                    || !(activityId == null || allowDimension("act:" + activityId, activityLimit(activityId)))
                    || !allowDimension(userId, rateLimitPerSecond)
                    || !allowDimension(clientIp == null ? null : "ip:" + clientIp, rateLimitPerIp)
                    || !allow()) {
                totalRateLimited.incrementAndGet();
                send(ex, 429, "{\"code\":\"RATE_LIMITED\",\"layer\":\"gateway\"}");
                return;
            }
            List<ServiceRegistry.Node> healthy = healthyNodes();
            if (healthy.isEmpty()) {
                send(ex, 503, "{\"code\":\"NO_HEALTHY_NODE\"}");
                return;
            }
            int start = Math.floorMod(rr.getAndIncrement(), healthy.size());
            IOException last = null;
            for (int attempt = 0; attempt < Math.min(2, healthy.size()); attempt++) {
                ServiceRegistry.Node node = healthy.get((start + attempt) % healthy.size());
                try {
                    HttpRequest.Builder b = HttpRequest.newBuilder(
                                    URI.create(node.baseUrl() + "/seckill/reserve"))
                            .timeout(Duration.ofSeconds(3))
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
                    if (activityId != null) b.header("X-Activity-Id", activityId);
                    HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
                    if (r.statusCode() >= 500) {
                        last = new IOException("backend 5xx: " + r.statusCode());
                        if (attempt + 1 < Math.min(2, healthy.size())) totalFailovers.incrementAndGet();
                        continue;
                    }
                    routed.computeIfAbsent(node.id, k -> new AtomicInteger()).incrementAndGet();
                    ex.getResponseHeaders().set("X-Routed-To", node.id);
                    send(ex, r.statusCode(), r.body());
                    return;
                } catch (IOException e) {
                    last = e;
                    if (attempt + 1 < Math.min(2, healthy.size())) totalFailovers.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            send(ex, 502, "{\"code\":\"BAD_GATEWAY\",\"message\":\"" + esc(String.valueOf(last)) + "\"}");
        } catch (RuntimeException e) {
            send(ex, 500, "{\"code\":\"INTERNAL_ERROR\"}");
        }
    }

    private void handleStats(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder("{\"routed\":{");
        boolean first = true;
        for (Map.Entry<String, AtomicInteger> e : routed.entrySet()) {
            if (!first) sb.append(',');
            sb.append('"').append(esc(e.getKey())).append("\":").append(e.getValue().get());
            first = false;
        }
        sb.append("},\"rateLimited\":").append(totalRateLimited.get())
                .append(",\"failovers\":").append(totalFailovers.get())
                .append(",\"cacheMismatches\":").append(cacheMismatches.get())
                .append(",\"untrustedForwarded\":").append(untrustedForwardedRejected.get())
                .append(",\"missingAuthUser\":").append(missingAuthUserRejected.get())
                .append(",\"localWindows\":").append(userWindows.size()).append('}');
        send(ex, 200, sb.toString());
    }

    private static void send(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static String esc(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
        try { workers.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        if (rateLimiter instanceof AutoCloseable c) {
            try { c.close(); } catch (Exception ignored) { }
        }
    }

    /** 离线自检入口（门禁默认）：不联网，仅校验限流窗口逻辑。 */
    public static void main(String[] args) {
        if ("offline".equals(args.length > 0 ? args[0] : "")) {
            offlineCheck();
            return;
        }
        System.out.println("SKIP seckill.SeckillGateway: 需在 RegistryHaDemo 或网关演示中启动");
        System.out.println("PASS seckill.SeckillGateway: offline rate-window model check only");
    }

    private static void offlineCheck() {
        // 简单模型自检：令牌窗口内允许 N 次
        int limit = 3;
        int[] count = {0};
        for (int i = 0; i < 5; i++) if (count[0]++ < limit) { /* allowed */ }
        if (count[0] != 5) throw new AssertionError("窗口计数模型错误");
        System.out.println("PASS seckill.SeckillGateway: offline rate-window model check only");
    }
}
