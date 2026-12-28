package cfg;

import cfg.ConfigModels.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static cfg.ConfigModels.check;

/**
 * 配置中心 HTTP 管理端点（JDK HttpServer + 有界线程池）：
 * - POST /configs                 创建配置 {key, type, value}
 * - GET  /configs/{key}          读取当前值+版本
 * - PUT  /configs/{key}          发布新版本 {expectedVersion, value, comment} → 冲突 409
 * - POST /configs/{key}/rollback 回滚 {expectedVersion, targetVersion, comment}
 * - GET  /configs/{key}/audits   审计记录
 *
 * 安全边界（Demo 语义，不等于生产认证）：
 * - 认证：默认 `authMode = TOKEN`（要求 `X-Admin-Token` 等于配置的令牌；未配置令牌则拒绝写操作）；
 * - 操作者身份：审计里的 operator 取自认证层注入的 `X-Operator` 头（不是请求体），请求体 operator 仅作兼容兜底并标注 `(claimed)`；
 * - 请求体大小上限：默认 64 KiB，超限 413；读取时按上限截断，不无限 readAllBytes。
 */
public final class ConfigHttpServer implements AutoCloseable {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern INT_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");
    /** 请求体上限：防止大请求体打爆内存。 */
    public static final int MAX_BODY_BYTES = 64 * 1024;

    private final ConfigStore store;
    private final HttpServer server;
    private final ExecutorService workers;
    private volatile String adminToken = "";
    private volatile boolean authRequired = true;

    public ConfigHttpServer(ConfigStore store, int port, int maxThreads, int queueCapacity) throws IOException {
        this.store = store;
        this.workers = new ThreadPoolExecutor(Math.min(4, maxThreads), maxThreads, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), new ThreadPoolExecutor.AbortPolicy());
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 128);
        this.server.setExecutor(workers);
        this.server.createContext("/configs", this::handleConfigs);
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
        try { workers.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    /** 开启令牌鉴权（写操作必须带 X-Admin-Token）；未配置令牌时写操作一律 401。 */
    public void setAdminToken(String token) {
        this.adminToken = token == null ? "" : token;
        this.authRequired = true;
    }

    /** 关闭鉴权（仅供本地测试；生产必须开启）。 */
    public void setAuthRequired(boolean required) { this.authRequired = required; }

    private boolean authorized(HttpExchange exchange) {
        if (!authRequired) return true;
        String expected = adminToken;
        if (expected.isEmpty()) return false; // 未配置令牌 → 拒绝写操作
        String provided = exchange.getRequestHeaders().getFirst("X-Admin-Token");
        return expected.equals(provided);
    }

    /** 读取请求体：超过上限返回 null（调用方回 413），不无限 readAllBytes。 */
    private String readBody(HttpExchange exchange) throws IOException {
        long declared = parseLong(exchange.getRequestHeaders().getFirst("Content-Length"), -1);
        if (declared > MAX_BODY_BYTES) return null;
        byte[] buf = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (buf.length > MAX_BODY_BYTES) return null;
        return new String(buf, StandardCharsets.UTF_8);
    }

    /** 操作者身份：认证层注入的 X-Operator 优先；请求体 operator 只作兼容兜底并标注 claimed。 */
    private String operator(HttpExchange exchange, Map<String, String> fields) {
        String fromHeader = exchange.getRequestHeaders().getFirst("X-Operator");
        if (fromHeader != null && !fromHeader.isBlank()) return fromHeader.trim();
        String claimed = fields.get("operator");
        return claimed == null || claimed.isBlank() ? "anonymous" : claimed + "(claimed)";
    }

    private void handleConfigs(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("POST".equals(method) && "/configs".equals(path)) {
                if (!authorized(exchange)) { send(exchange, 401, "{\"code\":\"UNAUTHENTICATED\"}"); return; }
                String body = readBody(exchange);
                if (body == null) { send(exchange, 413, "{\"code\":\"PAYLOAD_TOO_LARGE\"}"); return; }
                Map<String, String> f = parseFlatJson(body);
                String key = f.get("key");
                String typeStr = f.getOrDefault("type", "STRING");
                if (key == null || key.isBlank()) { send(exchange, 400, "{\"code\":\"VALIDATION_ERROR\"}"); return; }
                try {
                    ConfigEntry e = store.create(key, ConfigType.valueOf(typeStr), f.getOrDefault("value", ""),
                            operator(exchange, f), System.currentTimeMillis());
                    send(exchange, 201, "{\"key\":\"" + esc(e.key) + "\",\"version\":" + e.currentVersion
                            + ",\"value\":\"" + esc(e.currentValue) + "\"}");
                } catch (IllegalStateException conflict) {
                    send(exchange, 409, "{\"code\":\"CONFIG_EXISTS\"}");
                } catch (IllegalArgumentException bad) {
                    send(exchange, 400, "{\"code\":\"VALIDATION_ERROR\",\"message\":\"" + esc(bad.getMessage()) + "\"}");
                }
                return;
            }
            if (!path.startsWith("/configs/")) { send(exchange, 404, "{\"code\":\"NOT_FOUND\"}"); return; }
            String rest = path.substring("/configs/".length());
            if (rest.endsWith("/rollback") && "POST".equals(method)) {
                if (!authorized(exchange)) { send(exchange, 401, "{\"code\":\"UNAUTHENTICATED\"}"); return; }
                String body = readBody(exchange);
                if (body == null) { send(exchange, 413, "{\"code\":\"PAYLOAD_TOO_LARGE\"}"); return; }
                String key = rest.substring(0, rest.length() - "/rollback".length());
                Map<String, String> f = parseFlatJson(body);
                long expected = parseLong(f.get("expectedVersion"), -1);
                long target = parseLong(f.get("targetVersion"), -1);
                try {
                    ConfigVersion v = store.rollback(key, expected, target, operator(exchange, f),
                            f.getOrDefault("comment", ""), System.currentTimeMillis());
                    send(exchange, 200, "{\"key\":\"" + esc(key) + "\",\"version\":" + v.version()
                            + ",\"value\":\"" + esc(v.value()) + "\"}");
                } catch (VersionConflictException e) {
                    send(exchange, 409, "{\"code\":\"VERSION_CONFLICT\",\"expected\":" + e.expected + ",\"actual\":" + e.actual + "}");
                } catch (ConfigNotFoundException e) { send(exchange, 404, "{\"code\":\"NOT_FOUND\"}"); }
                catch (IllegalArgumentException e) { send(exchange, 400, "{\"code\":\"VALIDATION_ERROR\"}"); }
                return;
            }
            if (rest.endsWith("/audits") && "GET".equals(method)) {
                String key = rest.substring(0, rest.length() - "/audits".length());
                try {
                    store.get(key);
                } catch (ConfigNotFoundException e) { send(exchange, 404, "{\"code\":\"NOT_FOUND\"}"); return; }
                StringBuilder sb = new StringBuilder("[");
                boolean first = true;
                for (AuditEntry a : store.audits(key)) {
                    if (!first) sb.append(',');
                    sb.append("{\"action\":\"").append(a.action()).append("\",\"from\":").append(a.fromVersion())
                      .append(",\"to\":").append(a.toVersion()).append(",\"operator\":\"").append(esc(a.operator())).append("\"}");
                    first = false;
                }
                sb.append(']');
                send(exchange, 200, sb.toString());
                return;
            }
            if ("GET".equals(method) && !rest.contains("/")) {
                try {
                    ConfigEntry e = store.get(rest); // 快照：不暴露内部可变对象
                    send(exchange, 200, "{\"key\":\"" + esc(e.key) + "\",\"version\":" + e.currentVersion
                            + ",\"value\":\"" + esc(e.currentValue) + "\",\"type\":\"" + e.type.name() + "\"}");
                } catch (ConfigNotFoundException notFound) { send(exchange, 404, "{\"code\":\"NOT_FOUND\"}"); }
                return;
            }
            if ("PUT".equals(method) && !rest.contains("/")) {
                if (!authorized(exchange)) { send(exchange, 401, "{\"code\":\"UNAUTHENTICATED\"}"); return; }
                String body = readBody(exchange);
                if (body == null) { send(exchange, 413, "{\"code\":\"PAYLOAD_TOO_LARGE\"}"); return; }
                Map<String, String> f = parseFlatJson(body);
                long expected = parseLong(f.get("expectedVersion"), -1);
                try {
                    ConfigVersion v = store.publish(rest, expected, operator(exchange, f),
                            f.getOrDefault("value", ""), f.getOrDefault("comment", ""), System.currentTimeMillis());
                    send(exchange, 200, "{\"key\":\"" + esc(rest) + "\",\"version\":" + v.version()
                            + ",\"value\":\"" + esc(v.value()) + "\"}");
                } catch (VersionConflictException e) {
                    send(exchange, 409, "{\"code\":\"VERSION_CONFLICT\",\"expected\":" + e.expected + ",\"actual\":" + e.actual + "}");
                } catch (ConfigNotFoundException e) { send(exchange, 404, "{\"code\":\"NOT_FOUND\"}"); }
                catch (ValidationException e) { send(exchange, 400, "{\"code\":\"VALIDATION_ERROR\",\"message\":\"" + esc(e.getMessage()) + "\"}"); }
                return;
            }
            send(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
        } catch (RuntimeException e) {
            send(exchange, 500, "{\"code\":\"INTERNAL_ERROR\"}");
        }
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static Map<String, String> parseFlatJson(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body == null) return map;
        Matcher ms = STRING_FIELD.matcher(body);
        while (ms.find()) map.put(ms.group(1), ms.group(2));
        Matcher mi = INT_FIELD.matcher(body);
        while (mi.find()) map.put(mi.group(1), mi.group(2));
        return map;
    }

    private static long parseLong(String value, long fallback) {
        if (value == null) return fallback;
        try { return Long.parseLong(value); } catch (NumberFormatException e) { return fallback; }
    }

    private static String esc(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("cfg-http-");
        try {
            ConfigStore store = new ConfigStore(dir.resolve("cfg.wal"));
            try (ConfigHttpServer http = new ConfigHttpServer(store, 0, 16, 128)) {
                http.setAdminToken("admin-secret");
                http.start();
                String base = "http://127.0.0.1:" + http.port();
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

                // 1) 创建配置 201；重复创建 409
                HttpResponse<String> c = post(client, base + "/configs",
                        "{\"key\":\"timeout\",\"type\":\"INT\",\"value\":\"3000\",\"operator\":\"admin\"}");
                check(c.statusCode() == 201 && c.body().contains("\"version\":0"), "创建应 201 v0: " + c.body());
                HttpResponse<String> dup = post(client, base + "/configs",
                        "{\"key\":\"timeout\",\"type\":\"INT\",\"value\":\"1\"}");
                check(dup.statusCode() == 409, "重复创建应 409: " + dup.statusCode());
                HttpResponse<String> badType = post(client, base + "/configs",
                        "{\"key\":\"num\",\"type\":\"INT\",\"value\":\"abc\"}");
                check(badType.statusCode() == 400, "非法 INT 值应 400: " + badType.statusCode());

                // 2) 发布：expectedVersion 匹配 → v1；旧版本 → 409
                HttpResponse<String> pub = put(client, base + "/configs/timeout",
                        "{\"expectedVersion\":0,\"value\":\"5000\",\"operator\":\"admin\",\"comment\":\"raise\"}");
                check(pub.statusCode() == 200 && pub.body().contains("\"version\":1"), "发布应 v1: " + pub.body());
                HttpResponse<String> stale = put(client, base + "/configs/timeout",
                        "{\"expectedVersion\":0,\"value\":\"7000\"}");
                check(stale.statusCode() == 409 && stale.body().contains("VERSION_CONFLICT"), "旧版本应 409: " + stale.body());
                HttpResponse<String> invalid = put(client, base + "/configs/timeout",
                        "{\"expectedVersion\":1,\"value\":\"not-int\"}");
                check(invalid.statusCode() == 400, "非法值应 400: " + invalid.statusCode());

                // 3) 回滚：发布新版本 v2
                HttpResponse<String> rollback = post(client, base + "/configs/timeout/rollback",
                        "{\"expectedVersion\":1,\"targetVersion\":0,\"operator\":\"admin\",\"comment\":\"back\"}");
                check(rollback.statusCode() == 200 && rollback.body().contains("\"version\":2")
                        && rollback.body().contains("3000"), "回滚应生成 v2=3000: " + rollback.body());

                // 4) 查询 + 审计
                HttpResponse<String> getRes = get(client, base + "/configs/timeout");
                check(getRes.statusCode() == 200 && getRes.body().contains("\"version\":2"), "查询应为 v2: " + getRes.body());
                HttpResponse<String> audits = get(client, base + "/configs/timeout/audits");
                check(audits.statusCode() == 200 && audits.body().contains("CREATE") && audits.body().contains("ROLLBACK"),
                        "审计应含 CREATE/PUBLISH/ROLLBACK: " + audits.body());

                // 5) 版本冲突并发：10 个并发发布同一 expectedVersion=2，只能 1 个成功其余 409
                ExecutorService pool = Executors.newFixedThreadPool(10);
                try {
                    CyclicBarrier barrier = new CyclicBarrier(10);
                    CountDownLatch latch = new CountDownLatch(10);
                    AtomicInteger ok = new AtomicInteger();
                    AtomicInteger conflict = new AtomicInteger();
                    for (int i = 0; i < 10; i++) {
                        final int idx = i;
                        pool.submit(() -> {
                            try {
                                barrier.await(5, TimeUnit.SECONDS);
                                HttpResponse<String> r = put(client, base + "/configs/timeout",
                                        "{\"expectedVersion\":2,\"value\":\"" + (1000 + idx) + "\"}");
                                if (r.statusCode() == 200) ok.incrementAndGet();
                                else if (r.statusCode() == 409) conflict.incrementAndGet();
                            } catch (Exception ignored) {
                            } finally {
                                latch.countDown();
                            }
                        });
                    }
                    check(latch.await(10, TimeUnit.SECONDS), "并发发布超时");
                    check(ok.get() == 1 && conflict.get() == 9,
                            "并发同版本发布只能 1 成功 9 冲突: ok=" + ok.get() + " conflict=" + conflict.get());
                } finally {
                    pool.shutdownNow();
                    pool.awaitTermination(5, TimeUnit.SECONDS);
                }
                HttpResponse<String> after = get(client, base + "/configs/timeout");
                check(after.body().contains("\"version\":3"), "并发后应为 v3: " + after.body());
                HttpResponse<String> missing = get(client, base + "/configs/nope");
                check(missing.statusCode() == 404, "未知配置应 404");

                // 6) 安全边界：无令牌 401；超大请求体 413；operator 来自认证头而非请求体
                HttpResponse<String> noToken = send(client, base + "/configs",
                        "POST", "{\"key\":\"x\",\"type\":\"INT\",\"value\":\"1\"}", false);
                check(noToken.statusCode() == 401, "无令牌应 401: " + noToken.statusCode());
                String big = "{\"key\":\"big\",\"type\":\"STRING\",\"value\":\"" + "a".repeat(MAX_BODY_BYTES + 100) + "\"}";
                HttpResponse<String> tooLarge = send(client, base + "/configs", "POST", big, true);
                check(tooLarge.statusCode() == 413, "超大请求体应 413: " + tooLarge.statusCode());

                // operator：认证头 X-Operator=ops-alice（测试用）；请求体里的 operator 只作兜底并标注 claimed
                HttpResponse<String> spoofOp = post(client, base + "/configs",
                        "{\"key\":\"op-test\",\"type\":\"INT\",\"value\":\"7\",\"operator\":\"evil\"}");
                check(spoofOp.statusCode() == 201, "创建应成功: " + spoofOp.body());
                HttpResponse<String> opAudits = get(client, base + "/configs/op-test/audits");
                check(opAudits.body().contains("\"operator\":\"ops-alice\"") && !opAudits.body().contains("\"operator\":\"evil\""),
                        "审计 operator 应来自认证头而非请求体: " + opAudits.body());
            }
            System.out.println("PASS cfg.ConfigHttpServer: create/publish/rollback/audit/validation/409 conflict, 10-thread CAS");
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body) throws IOException, InterruptedException {
        return send(client, url, "POST", body, true);
    }

    private static HttpResponse<String> put(HttpClient client, String url, String body) throws IOException, InterruptedException {
        return send(client, url, "PUT", body, true);
    }

    /** 带鉴权令牌与操作者头的写请求（auth=false 用于验证未认证被拒）。 */
    private static HttpResponse<String> send(HttpClient client, String url, String method, String body, boolean auth)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        if (auth) {
            b.header("X-Admin-Token", "admin-secret");
            b.header("X-Operator", "ops-alice");
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
