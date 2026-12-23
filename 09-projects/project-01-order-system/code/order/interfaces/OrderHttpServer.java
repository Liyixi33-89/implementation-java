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
 */
public final class OrderHttpServer implements AutoCloseable {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern INT_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");

    private final OrderApplication app;
    private final HttpServer server;
    private final ExecutorService workers;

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

    private void handleOrders(HttpExchange exchange) throws IOException {
        String traceId = traceId(exchange);
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String userId = exchange.getRequestHeaders().getFirst("X-User-Id");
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

                // 5) 支付与取消 HTTP 并发竞争：一个 200、一个 409
                ExecutorService callers = Executors.newFixedThreadPool(2);
                try {
                    CyclicBarrier barrier = new CyclicBarrier(2);
                    CountDownLatch latch = new CountDownLatch(2);
                    AtomicInteger ok200 = new AtomicInteger();
                    AtomicInteger err409 = new AtomicInteger();
                    callers.submit(() -> {
                        try {
                            barrier.await(5, TimeUnit.SECONDS);
                            int code = post(client, base + "/api/orders/" + orderNo + "/pay", "alice", null, "").statusCode();
                            if (code == 200) ok200.incrementAndGet();
                            else if (code == 409) err409.incrementAndGet();
                        } catch (Exception ignored) {
                        } finally {
                            latch.countDown();
                        }
                    });
                    callers.submit(() -> {
                        try {
                            barrier.await(5, TimeUnit.SECONDS);
                            int code = post(client, base + "/api/orders/" + orderNo + "/cancel", "alice", null, "").statusCode();
                            if (code == 200) ok200.incrementAndGet();
                            else if (code == 409) err409.incrementAndGet();
                        } catch (Exception ignored) {
                        } finally {
                            latch.countDown();
                        }
                    });
                    check(latch.await(5, TimeUnit.SECONDS), "HTTP 竞争超时");
                    check(ok200.get() == 1 && err409.get() == 1,
                            "HTTP 支付取消竞争必须 1 个 200、1 个 409: ok=" + ok200.get() + ", c=" + err409.get());
                } finally {
                    callers.shutdownNow();
                    callers.awaitTermination(5, TimeUnit.SECONDS);
                }

                // 6) 查询步骤 5 竞争收敛后的真实可用库存（pay 赢剩 18，cancel 赢剩 20），再 30 并发抢购
                HttpResponse<String> beforeFlash = get(client, base + "/api/skus/sku-book", null);
                int remaining = parseIntOrDefault(parseFlatJson(beforeFlash.body()).get("available"), -1);
                check(remaining == 18 || remaining == 20, "竞争后可用库存只可能是 18 或 20: " + remaining);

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
            System.out.println("PASS order.interfaces.OrderHttpServer: HTTP 401/400/201/200/403/409/422, pay-cancel race, outbox, reconcile");
        } finally {
            Files.walk(tempDir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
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
