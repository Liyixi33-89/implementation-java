package order.interfaces;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import order.application.OrderApplication;
import order.domain.OrderDomain.*;
import order.infrastructure.WalOrderStore;

import static order.domain.OrderDomain.check;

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
import java.util.UUID;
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

/**
 * 零第三方依赖真实 HTTP 服务端（JDK 21 HttpServer + 有界线程池）：
 * 暴露订单、库存、Outbox 中继与对账端点，并由内建 main 通过 HttpClient 跑端到端闭环验证。
 *
 * ⚠️ 认证边界（教学 Demo 语义，不等于生产认证）：
 * HTTP Request → Authentication → Authenticated Principal → OrderApplication → OrderStore。
 * 默认 {@code identityMode = TEST_HEADER}：X-User-Id 只是「测试身份注入」，客户端可以伪造，绝不能当作已认证；
 * 生产/联调应开启 {@code setIdentityMode(TRUSTED_PRINCIPAL)}，只接受认证层注入的
 * {@code X-Authenticated-User}（且可加 {@code setRequiredPrincipalPrefix} 约束），
 * 或在反向代理层完成认证后由网关覆写该头。
 *
 * 内部管理端点（/api/internal/**）：默认要求 {@code X-Internal-Token} 等于配置的内部令牌；
 * 未配置令牌时仅允许回环访问（127.0.0.1），经代理暴露必须配置令牌或网络隔离。
 */
public final class OrderHttpServer implements AutoCloseable {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern INT_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");

    /** 身份来源模式：TEST_HEADER = 测试注入（X-User-Id，可伪造）；TRUSTED_PRINCIPAL = 仅认证层注入。 */
    public enum IdentityMode { TEST_HEADER, TRUSTED_PRINCIPAL }

    private final OrderApplication app;
    private final HttpServer server;
    private final ExecutorService workers;
    private volatile IdentityMode identityMode = IdentityMode.TEST_HEADER;
    /** 内部管理端点令牌；为空表示只允许回环访问。 */
    private volatile String internalToken = "";
    /** 可信身份头（由认证层/网关覆写）；默认 X-Authenticated-User。 */
    private volatile String principalHeader = "X-Authenticated-User";

    public OrderHttpServer(OrderApplication app, int port, int maxThreads, int queueCapacity) throws IOException {
        this.app = app;
        this.workers = new ThreadPoolExecutor(
                Math.min(4, maxThreads),
                maxThreads,
                30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                new ThreadPoolExecutor.AbortPolicy());
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 128);
        this.server.setExecutor(workers);
        this.server.createContext("/api/orders", this::handleOrders);
        this.server.createContext("/api/skus/", this::handleSkus);
        this.server.createContext("/api/internal/outbox/relay", this::handleRelay);
        this.server.createContext("/api/internal/reconcile", this::handleReconcile);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
        try {
            workers.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    public void setIdentityMode(IdentityMode mode) { this.identityMode = mode == null ? IdentityMode.TEST_HEADER : mode; }
    public void setInternalToken(String token) { this.internalToken = token == null ? "" : token; }
    public void setPrincipalHeader(String header) { this.principalHeader = header == null || header.isBlank() ? "X-Authenticated-User" : header; }
    public IdentityMode identityMode() { return identityMode; }

    /**
     * 解析请求身份（认证边界）：TRUSTED_PRINCIPAL 只认认证层注入的 principal 头；
     * TEST_HEADER 才回退到 X-User-Id（测试身份注入，可被客户端伪造）。
     */
    private String resolvePrincipal(HttpExchange exchange) {
        String authenticated = exchange.getRequestHeaders().getFirst(principalHeader);
        if (authenticated != null && !authenticated.isBlank()) return authenticated.trim();
        if (identityMode == IdentityMode.TRUSTED_PRINCIPAL) return null; // 未认证 → 调用方返回 401
        return exchange.getRequestHeaders().getFirst("X-User-Id");
    }

    /** 内部管理端点鉴权：配置了令牌则必须匹配；未配置则仅允许回环地址访问。 */
    private boolean internalAllowed(HttpExchange exchange) {
        String expected = internalToken;
        if (!expected.isEmpty()) {
            String provided = exchange.getRequestHeaders().getFirst("X-Internal-Token");
            return expected.equals(provided);
        }
        return exchange.getRemoteAddress() != null && exchange.getRemoteAddress().getAddress() != null
                && exchange.getRemoteAddress().getAddress().isLoopbackAddress();
    }

    private void handleOrders(HttpExchange exchange) throws IOException {
        String traceId = traceId(exchange);
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String userId = resolvePrincipal(exchange);
            if ("POST".equals(method) && "/api/orders".equals(path)) {
                String requestId = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> fields = parseFlatJson(body);
                String sku = fields.get("sku");
                int qty = parseIntOrDefault(fields.get("quantity"), -1);
                PlaceOrderResult result = app.placeOrder(userId, requestId, sku, qty, System.currentTimeMillis());
                int status = result.replayed() ? 200 : 201;
                sendJson(exchange, status, traceId, orderJson(result.order(), result.replayed()));
                return;
            }
            if (path.startsWith("/api/orders/")) {
                String rest = path.substring("/api/orders/".length());
                if ("GET".equals(method) && !rest.contains("/")) {
                    OrderRecord order = app.getOrder(userId, rest);
                    sendJson(exchange, 200, traceId, orderJson(order, false));
                    return;
                }
                if ("POST".equals(method) && rest.endsWith("/pay")) {
                    String orderNo = rest.substring(0, rest.length() - "/pay".length());
                    OrderRecord paid = app.payOrder(userId, orderNo, System.currentTimeMillis());
                    sendJson(exchange, 200, traceId, orderJson(paid, false));
                    return;
                }
                if ("POST".equals(method) && rest.endsWith("/cancel")) {
                    String orderNo = rest.substring(0, rest.length() - "/cancel".length());
                    OrderRecord cancelled = app.cancelOrder(userId, orderNo, System.currentTimeMillis());
                    sendJson(exchange, 200, traceId, orderJson(cancelled, false));
                    return;
                }
            }
            sendJson(exchange, 404, traceId, "{\"code\":\"NOT_FOUND\",\"message\":\"路由不存在\"}");
        } catch (BusinessException e) {
            sendJson(exchange, e.code.httpStatus, traceId, errorJson(e, traceId));
        } catch (RuntimeException e) {
            sendJson(exchange, 500, traceId, "{\"code\":\"INTERNAL_ERROR\",\"message\":\"服务器内部错误\"}");
        }
    }

    private void handleSkus(HttpExchange exchange) throws IOException {
        String traceId = traceId(exchange);
        try {
            if (!"GET".equals(exchange.getRequestMethod())) {
                sendJson(exchange, 405, traceId, "{\"code\":\"METHOD_NOT_ALLOWED\"}");
                return;
            }
            String sku = exchange.getRequestURI().getPath().substring("/api/skus/".length());
            StockItem item = app.getSku(sku);
            sendJson(exchange, 200, traceId,
                    "{\"sku\":\"" + esc(item.sku()) + "\",\"unitPriceCents\":" + item.unitPriceCents()
                            + ",\"total\":" + item.total() + ",\"available\":" + item.available()
                            + ",\"locked\":" + item.locked() + ",\"sold\":" + item.sold() + "}");
        } catch (BusinessException e) {
            sendJson(exchange, e.code.httpStatus, traceId, errorJson(e, traceId));
        }
    }

    private void handleRelay(HttpExchange exchange) throws IOException {
        String traceId = traceId(exchange);
        if (!internalAllowed(exchange)) {
            sendJson(exchange, 403, traceId, "{\"code\":\"FORBIDDEN\",\"message\":\"内部端点需要鉴权\"}");
            return;
        }
        if (!"POST".equals(exchange.getRequestMethod())) {
            sendJson(exchange, 405, traceId, "{\"code\":\"METHOD_NOT_ALLOWED\"}");
            return;
        }
        OrderApplication.RelaySummary summary = app.relayOutbox("http-relay", System.currentTimeMillis(), 100, false);
        sendJson(exchange, 200, traceId,
                "{\"claimed\":" + summary.claimed() + ",\"deliveredFresh\":" + summary.deliveredFresh()
                        + ",\"deliveredDuplicate\":" + summary.deliveredDuplicate()
                        + ",\"confirmRejected\":" + summary.confirmRejected() + "}");
    }

    private void handleReconcile(HttpExchange exchange) throws IOException {
        String traceId = traceId(exchange);
        if (!internalAllowed(exchange)) {
            sendJson(exchange, 403, traceId, "{\"code\":\"FORBIDDEN\",\"message\":\"内部端点需要鉴权\"}");
            return;
        }
        List<String> diffs = app.reconcile();
        sendJson(exchange, 200, traceId, "{\"diffCount\":" + diffs.size() + ",\"ok\":" + diffs.isEmpty() + "}");
    }

    private static String traceId(HttpExchange exchange) {
        String incoming = exchange.getRequestHeaders().getFirst("X-Trace-Id");
        return (incoming == null || incoming.isBlank()) ? UUID.randomUUID().toString() : incoming;
    }

    private static void sendJson(HttpExchange exchange, int status, String traceId, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("X-Trace-Id", traceId);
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

    private static int parseIntOrDefault(String value, int fallback) {
        if (value == null) return fallback;
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { return fallback; }
    }

    private static String orderJson(OrderRecord o, boolean replayed) {
        return "{\"orderNo\":\"" + esc(o.orderNo()) + "\",\"userId\":\"" + esc(o.userId())
                + "\",\"sku\":\"" + esc(o.sku()) + "\",\"quantity\":" + o.quantity()
                + ",\"totalAmountCents\":" + o.totalAmountCents() + ",\"status\":\"" + o.status()
                + "\",\"version\":" + o.version() + ",\"replayed\":" + replayed + "}";
    }

    private static String errorJson(BusinessException e, String traceId) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"code\":\"").append(e.code.name()).append("\",\"message\":\"").append(esc(e.getMessage()))
          .append("\",\"traceId\":\"").append(esc(traceId)).append("\",\"errors\":[");
        for (int i = 0; i < e.errors.size(); i++) {
            FieldError fe = e.errors.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"field\":\"").append(esc(fe.field())).append("\",\"code\":\"").append(esc(fe.code())).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static void main(String[] args) throws Exception {
        Path tempDir = Files.createTempDirectory("order-http-e2e-");
        try {
            WalOrderStore store = new WalOrderStore(tempDir.resolve("http-orders.wal"));
            store.seedSku("sku-book", 4500, 20);
            OrderApplication app = new OrderApplication(store);

            try (OrderHttpServer http = new OrderHttpServer(app, 0, 16, 128)) {
                http.start();
                String base = "http://127.0.0.1:" + http.port();
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

                // 1) 缺身份 401
                HttpResponse<String> unauth = post(client, base + "/api/orders", null, "k1", "{\"sku\":\"sku-book\",\"quantity\":1}");
                check(unauth.statusCode() == 401 && unauth.headers().firstValue("X-Trace-Id").isPresent(),
                        "缺身份应 401 且含 TraceId: " + unauth.statusCode());

                // 2) 非法参数 400
                HttpResponse<String> bad = post(client, base + "/api/orders", "alice", "", "{\"sku\":\"\",\"quantity\":0}");
                check(bad.statusCode() == 400 && bad.body().contains("VALIDATION_ERROR"), "非法参数应 400: " + bad.body());

                // 3) 正常下单 201 + 重复请求 200 回放 + 同键不同参 409
                HttpResponse<String> created = post(client, base + "/api/orders", "alice", "idem-1",
                        "{\"sku\":\"sku-book\",\"quantity\":2}");
                check(created.statusCode() == 201 && created.body().contains("\"totalAmountCents\":9000"),
                        "正常下单应 201 且服务端计价 9000: " + created.body());
                String orderNo = parseFlatJson(created.body()).get("orderNo");

                HttpResponse<String> replay = post(client, base + "/api/orders", "alice", "idem-1",
                        "{\"sku\":\"sku-book\",\"quantity\":2}");
                check(replay.statusCode() == 200 && replay.body().contains("\"replayed\":true")
                        && replay.body().contains(orderNo), "重复请求应 200 回放原单: " + replay.body());

                HttpResponse<String> conflict = post(client, base + "/api/orders", "alice", "idem-1",
                        "{\"sku\":\"sku-book\",\"quantity\":3}");
                check(conflict.statusCode() == 409 && conflict.body().contains("IDEMPOTENCY_CONFLICT"),
                        "同键不同参应 409: " + conflict.body());

                // 4) 越权访问他人订单 403
                HttpResponse<String> bobGet = get(client, base + "/api/orders/" + orderNo, "bob");
                check(bobGet.statusCode() == 403, "bob 查 alice 订单应 403: " + bobGet.statusCode());
                HttpResponse<String> bobPay = post(client, base + "/api/orders/" + orderNo + "/pay", "bob", null, "");
                check(bobPay.statusCode() == 403, "bob 付 alice 订单应 403: " + bobPay.statusCode());

                // 5) 支付与取消 HTTP 并发竞争：保留各自响应，区分赢家
                ExecutorService callers = Executors.newFixedThreadPool(2);
                int payStatus;
                int cancelStatus;
                try {
                    CyclicBarrier barrier = new CyclicBarrier(2);
                    var pay = callers.submit(() -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        return post(client, base + "/api/orders/" + orderNo + "/pay", "alice", null, "").statusCode();
                    });
                    var cancel = callers.submit(() -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        return post(client, base + "/api/orders/" + orderNo + "/cancel", "alice", null, "").statusCode();
                    });
                    payStatus = pay.get(5, TimeUnit.SECONDS);
                    cancelStatus = cancel.get(5, TimeUnit.SECONDS);
                } finally {
                    callers.shutdownNow();
                    callers.awaitTermination(5, TimeUnit.SECONDS);
                }
                boolean payWon = payStatus == 200 && cancelStatus == 409;
                boolean cancelWon = cancelStatus == 200 && payStatus == 409;
                check(payWon || cancelWon,
                        "HTTP 支付取消竞争必须 1 个 200、1 个 409: pay=" + payStatus + ", cancel=" + cancelStatus);

                // 6) 先验证可用库存符合赢家的业务效果，再用这个独立预期验证并发抢购。
                int expectedRemaining = payWon ? 18 : 20;
                HttpResponse<String> beforeFlash = get(client, base + "/api/skus/sku-book", null);
                check(beforeFlash.statusCode() == 200, "竞争后库存查询应返回 200: " + beforeFlash.statusCode());
                int remaining = parseIntOrDefault(parseFlatJson(beforeFlash.body()).get("available"), -1);
                check(remaining == expectedRemaining,
                        "竞争结束后库存与赢家不一致: pay=" + payStatus + ", cancel=" + cancelStatus
                                + ", expected=" + expectedRemaining + ", actual=" + remaining);

                ExecutorService buyers = Executors.newFixedThreadPool(30);
                try {
                    CyclicBarrier b2 = new CyclicBarrier(30);
                    CountDownLatch l2 = new CountDownLatch(30);
                    AtomicInteger c201 = new AtomicInteger();
                    AtomicInteger c422 = new AtomicInteger();
                    for (int i = 0; i < 30; i++) {
                        final int idx = i;
                        buyers.submit(() -> {
                            try {
                                b2.await(5, TimeUnit.SECONDS);
                                int sc = post(client, base + "/api/orders", "u-" + idx, "k-" + idx,
                                        "{\"sku\":\"sku-book\",\"quantity\":1}").statusCode();
                                if (sc == 201) c201.incrementAndGet();
                                else if (sc == 422) c422.incrementAndGet();
                            } catch (Exception ignored) {
                            } finally {
                                l2.countDown();
                            }
                        });
                    }
                    check(l2.await(5, TimeUnit.SECONDS), "并发抢购超时");
                    check(c201.get() == remaining && c422.get() == 30 - remaining,
                            "30 抢 " + remaining + " 应恰好 " + remaining + " 个 201: 201=" + c201.get() + ", 422=" + c422.get());
                } finally {
                    buyers.shutdownNow();
                    buyers.awaitTermination(5, TimeUnit.SECONDS);
                }

                // 7) Outbox relay + 对账无差异
                HttpResponse<String> relay = post(client, base + "/api/internal/outbox/relay", null, null, "");
                check(relay.statusCode() == 200 && relay.body().contains("\"confirmRejected\":0"), "Outbox relay 失败: " + relay.body());
                HttpResponse<String> reconcile = get(client, base + "/api/internal/reconcile", null);
                check(reconcile.statusCode() == 200 && reconcile.body().contains("\"ok\":true"), "对账应一致: " + reconcile.body());

                HttpResponse<String> skuRes = get(client, base + "/api/skus/sku-book", null);
                check(skuRes.statusCode() == 200 && skuRes.body().contains("\"available\":0"), "库存应已售罄/预扣完: " + skuRes.body());
            }

            // 8) 认证边界：TRUSTED_PRINCIPAL 下伪造 X-User-Id 无效（401）；带认证头才通过
            store.seedSku("sku-auth", 100, 5); // 独立 sku，避免受前面售罄影响
            HttpClient secureClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            try (OrderHttpServer secure = new OrderHttpServer(app, 0, 16, 128)) {
                secure.setIdentityMode(OrderHttpServer.IdentityMode.TRUSTED_PRINCIPAL);
                secure.setInternalToken("internal-secret");
                secure.start();
                String sbase = "http://127.0.0.1:" + secure.port();
                HttpClient client = secureClient;
                HttpResponse<String> spoof = post(client, sbase + "/api/orders", "victim", "k-spoof",
                        "{\"sku\":\"sku-auth\",\"quantity\":1}");
                check(spoof.statusCode() == 401, "TRUSTED_PRINCIPAL 下伪造 X-User-Id 应 401: " + spoof.statusCode());
                HttpResponse<String> authed = send(client, sbase + "/api/orders", "POST",
                        "{\"sku\":\"sku-auth\",\"quantity\":1}", Map.of("X-Authenticated-User", "alice", "Idempotency-Key", "k-auth"));
                check(authed.statusCode() == 201, "带认证层 principal 应 201: " + authed.statusCode());
                // 内部端点：缺令牌 403，带令牌 200
                HttpResponse<String> denied = send(client, sbase + "/api/internal/reconcile", "GET", "", Map.of());
                check(denied.statusCode() == 403, "无内部令牌应 403: " + denied.statusCode());
                HttpResponse<String> allowed = send(client, sbase + "/api/internal/reconcile", "GET", "",
                        Map.of("X-Internal-Token", "internal-secret"));
                check(allowed.statusCode() == 200, "带内部令牌应 200: " + allowed.statusCode());
            }
            System.out.println("PASS order.interfaces.OrderHttpServer: HTTP 401/400/201/200/403/409/422, pay-cancel race, outbox, reconcile, auth boundary");
        } finally {
            Files.walk(tempDir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    private static HttpResponse<String> send(HttpClient client, String url, String method, String body,
                                             Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3));
        if ("GET".equals(method)) builder.GET();
        else builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        headers.forEach(builder::header);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, String url, String userId, String idemKey, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (userId != null) builder.header("X-User-Id", userId);
        if (idemKey != null) builder.header("Idempotency-Key", idemKey);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, String url, String userId)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(3))
                .GET();
        if (userId != null) builder.header("X-User-Id", userId);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
