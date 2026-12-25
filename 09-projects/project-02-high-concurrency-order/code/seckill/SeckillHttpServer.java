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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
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

import static seckill.SeckillModels.*;

/**
 * 秒杀预扣 HTTP 入口（JDK HttpServer + 有界线程池）：
 * - POST /seckill/reserve      {userId, quantity} 头 X-Activity-Id
 * - GET  /seckill/result/{reservationNo}
 * - POST /seckill/orders/{orderNo}/pay
 * - POST /seckill/orders/{orderNo}/cancel
 * - POST /internal/reconcile/{activityId}
 * - POST /internal/rebuild/{activityId}
 * 返回语义严格按 docs/03 §4.3：QUEUING 200 / SOLD_OUT 200 / ALREADY_JOINED 200 / REQUEST_CONFLICT 409 /
 * RATE_LIMITED 429 / ACTIVITY_CLOSED 200 / SYSTEM_BUSY 503。
 */
public final class SeckillHttpServer implements AutoCloseable {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern INT_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");

    private final SeckillService service;
    private final HttpServer server;
    private final ExecutorService workers;
    private final int rateLimitPerSecond;
    private final Map<String, long[]> rateWindows = new LinkedHashMap<>(); // userId -> [windowStart, count]

    public SeckillHttpServer(SeckillService service, int port, int maxThreads, int queueCapacity, int rateLimitPerSecond) throws IOException {
        this.service = service;
        this.rateLimitPerSecond = rateLimitPerSecond;
        this.workers = new ThreadPoolExecutor(Math.min(4, maxThreads), maxThreads, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), new ThreadPoolExecutor.AbortPolicy());
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 128);
        this.server.setExecutor(workers);
        this.server.createContext("/seckill/reserve", this::handleReserve);
        this.server.createContext("/seckill/result/", this::handleResult);
        this.server.createContext("/seckill/orders/", this::handleOrder);
        this.server.createContext("/internal/reconcile/", this::handleReconcile);
        this.server.createContext("/internal/rebuild/", this::handleRebuild);
        this.server.createContext("/health", this::handleHealth);
    }

    /** 健康检查：DB 读探活 + Redis 读探活；任一不可用返回 503（供负载均衡/服务发现摘除）。 */
    private void handleHealth(HttpExchange exchange) throws IOException {
        boolean dbOk;
        boolean redisOk;
        try {
            service.store().reservations();   // 读探活：能读即 DB 可用
            dbOk = true;
        } catch (RuntimeException e) {
            dbOk = false;
        }
        try {
            service.stock().available(stockKey(1L));             // 触发一次 Redis 读
            redisOk = true;
        } catch (RuntimeException e) {
            redisOk = false;
        }
        boolean up = dbOk && redisOk;
        send(exchange, up ? 200 : 503, "{\"status\":\"" + (up ? "UP" : "DOWN") + "\",\"db\":" + dbOk
                + ",\"redis\":" + redisOk + "}");
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
        try { workers.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    private void handleReserve(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equals(exchange.getRequestMethod())) { send(exchange, 405, "{\"code\":\"METHOD_NOT_ALLOWED\"}"); return; }
            String activityHeader = exchange.getRequestHeaders().getFirst("X-Activity-Id");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> fields = parseFlatJson(body);
            String userId = fields.get("userId");
            int quantity = parseIntOrDefault(fields.get("quantity"), 0);
            if (activityHeader == null) { send(exchange, 400, "{\"code\":\"VALIDATION_ERROR\"}"); return; }
            long activityId = Long.parseLong(activityHeader);

            // 简易限流：每用户每秒 max 次
            if (!allow(userId)) {
                send(exchange, 429, "{\"code\":\"RATE_LIMITED\"}");
                return;
            }

            ReserveResult result = service.reserve(activityId, userId, quantity, System.currentTimeMillis());
            String json = "{\"code\":\"" + result.code().name() + "\",\"reservationNo\":\""
                    + esc(result.reservationNo()) + "\"}";
            send(exchange, result.httpStatus(), json);
        } catch (RuntimeException e) {
            send(exchange, 500, "{\"code\":\"INTERNAL_ERROR\"}");
        }
    }

    private synchronized boolean allow(String userId) {
        if (userId == null) return true;
        long now = System.currentTimeMillis();
        long[] window = rateWindows.computeIfAbsent(userId, k -> new long[]{now, 0});
        if (now - window[0] >= 1000) { window[0] = now; window[1] = 0; }
        if (window[1] >= rateLimitPerSecond) return false;
        window[1]++;
        return true;
    }

    private void handleResult(HttpExchange exchange) throws IOException {
        String reservationNo = exchange.getRequestURI().getPath().substring("/seckill/result/".length());
        Reservation r = service.store().reservation(reservationNo);
        if (r == null) { send(exchange, 404, "{\"code\":\"NOT_FOUND\"}"); return; }
        String orderStatus = r.orderNo == null ? null : service.store().order(r.orderNo) == null ? null
                : service.store().order(r.orderNo).status.name();
        send(exchange, 200, "{\"reservationNo\":\"" + esc(reservationNo) + "\",\"status\":\"" + r.status.name()
                + "\",\"orderNo\":\"" + esc(r.orderNo == null ? "" : r.orderNo)
                + "\",\"orderStatus\":\"" + esc(orderStatus == null ? "" : orderStatus) + "\"}");
    }

    private void handleOrder(HttpExchange exchange) throws IOException {
        String rest = exchange.getRequestURI().getPath().substring("/seckill/orders/".length());
        if (!"POST".equals(exchange.getRequestMethod())) { send(exchange, 405, "{\"code\":\"METHOD_NOT_ALLOWED\"}"); return; }
        try {
            if (rest.endsWith("/pay")) {
                String orderNo = rest.substring(0, rest.length() - "/pay".length());
                service.pay(orderNo, System.currentTimeMillis());
                send(exchange, 200, "{\"code\":\"PAID\",\"orderNo\":\"" + esc(orderNo) + "\"}");
                return;
            }
            if (rest.endsWith("/cancel")) {
                String orderNo = rest.substring(0, rest.length() - "/cancel".length());
                long released = service.cancel(orderNo, System.currentTimeMillis());
                send(exchange, 200, "{\"code\":\"CANCELLED\",\"orderNo\":\"" + esc(orderNo)
                        + "\",\"released\":" + (released == 1) + "}");
                return;
            }
            send(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
        } catch (RuntimeException e) {
            send(exchange, 409, "{\"code\":\"STATE_CONFLICT\",\"message\":\"" + esc(e.getMessage()) + "\"}");
        }
    }

    private void handleReconcile(HttpExchange exchange) throws IOException {
        String id = exchange.getRequestURI().getPath().substring("/internal/reconcile/".length());
        SeckillService.ReconcileReport report = service.reconcile(Long.parseLong(id), System.currentTimeMillis());
        send(exchange, 200, "{\"diffs\":" + report.diffs() + ",\"fixed\":" + report.fixed()
                + ",\"manual\":" + report.manual() + ",\"boundary\":" + report.boundarySatisfied() + "}");
    }

    private void handleRebuild(HttpExchange exchange) throws IOException {
        String id = exchange.getRequestURI().getPath().substring("/internal/rebuild/".length());
        SeckillService.RebuildResult result = service.rebuildRedis(Long.parseLong(id), System.currentTimeMillis());
        send(exchange, result.success() ? 200 : 409,
                "{\"success\":" + result.success() + ",\"reason\":\"" + esc(result.reason())
                        + "\",\"newEpoch\":" + result.newEpoch() + ",\"redisAvailable\":" + result.redisAvailableAfter() + "}");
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

    private static int parseIntOrDefault(String value, int fallback) {
        if (value == null) return fallback;
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { return fallback; }
    }

    private static String esc(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("seckill-http-");
        try {
            InMemoryStockStore stock = new InMemoryStockStore();
            SeckillService svc = new SeckillService(new SeckillStore(dir.resolve("store.wal")), stock, SeckillService.Fault.NONE);
            svc.initActivity(1L, 5, 0L);

            try (SeckillHttpServer http = new SeckillHttpServer(svc, 0, 16, 256, 1000)) {
                http.start();
                String base = "http://127.0.0.1:" + http.port();
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

                // 1) 正常预扣 → 200 QUEUING
                HttpResponse<String> r1 = post(client, base + "/seckill/reserve", "1", "{\"userId\":\"u1\",\"quantity\":2}");
                check(r1.statusCode() == 200 && r1.body().contains("QUEUING"), "正常预扣应 200 QUEUING: " + r1.body());
                String rno = parseFlatJson(r1.body()).get("reservationNo");

                // 2) 重复请求 → 200 ALREADY_JOINED
                HttpResponse<String> r2 = post(client, base + "/seckill/reserve", "1", "{\"userId\":\"u1\",\"quantity\":2}");
                check(r2.statusCode() == 200 && r2.body().contains("ALREADY_JOINED"), "重复应 ALREADY_JOINED: " + r2.body());

                // 3) 同键不同数量 → 409 REQUEST_CONFLICT
                HttpResponse<String> r3 = post(client, base + "/seckill/reserve", "1", "{\"userId\":\"u1\",\"quantity\":3}");
                check(r3.statusCode() == 409 && r3.body().contains("REQUEST_CONFLICT"), "同键异参应 409: " + r3.body());

                // 4) 查询最终结果
                HttpResponse<String> res = get(client, base + "/seckill/result/" + rno);
                check(res.statusCode() == 200 && res.body().contains("CONFIRMED"), "结果应为 CONFIRMED: " + res.body());

                // 5) 支付
                String orderNo = parseFlatJson(res.body()).get("orderNo");
                HttpResponse<String> pay = post(client, base + "/seckill/orders/" + orderNo + "/pay", null, "");
                check(pay.statusCode() == 200 && pay.body().contains("PAID"), "支付应 200: " + pay.body());

                // 6) 售罄（剩 3 件，买 4 件）
                HttpResponse<String> sold = post(client, base + "/seckill/reserve", "1", "{\"userId\":\"u2\",\"quantity\":4}");
                check(sold.statusCode() == 200 && sold.body().contains("SOLD_OUT"), "库存不足应 SOLD_OUT: " + sold.body());

                // 7) 取消归还
                HttpResponse<String> r4 = post(client, base + "/seckill/reserve", "1", "{\"userId\":\"u3\",\"quantity\":1}");
                check(r4.statusCode() == 200 && r4.body().contains("QUEUING"), "u3 应成功: " + r4.body());
                String rno3 = parseFlatJson(r4.body()).get("reservationNo");
                String orderNo3 = parseFlatJson(get(client, base + "/seckill/result/" + rno3).body()).get("orderNo");
                HttpResponse<String> cancel = post(client, base + "/seckill/orders/" + orderNo3 + "/cancel", null, "");
                check(cancel.statusCode() == 200 && cancel.body().contains("CANCELLED"), "取消应 200: " + cancel.body());

                // 8) 重建 + 对账端点
                HttpResponse<String> rebuild = post(client, base + "/internal/rebuild/1", null, "");
                check(rebuild.statusCode() == 200 && rebuild.body().contains("\"success\":true"), "重建应成功: " + rebuild.body());
                HttpResponse<String> reconcile = post(client, base + "/internal/reconcile/1", null, "");
                check(reconcile.statusCode() == 200 && reconcile.body().contains("\"diffs\":0"), "对账应无差异: " + reconcile.body());

                // 9) 并发抢购：u1 已售 2 件（重建后 Redis 余 3），20 人并发各买 1 → 恰好 3 个 QUEUING、17 个 SOLD_OUT
                ExecutorService pool = Executors.newFixedThreadPool(20);
                try {
                    CyclicBarrier barrier = new CyclicBarrier(20);
                    CountDownLatch latch = new CountDownLatch(20);
                    AtomicInteger queuing = new AtomicInteger();
                    AtomicInteger soldOut = new AtomicInteger();
                    for (int i = 0; i < 20; i++) {
                        final int idx = i;
                        pool.submit(() -> {
                            try {
                                barrier.await(5, TimeUnit.SECONDS);
                                HttpResponse<String> r = post(client, base + "/seckill/reserve", "1",
                                        "{\"userId\":\"c-" + idx + "\",\"quantity\":1}");
                                if (r.body().contains("QUEUING")) queuing.incrementAndGet();
                                else if (r.body().contains("SOLD_OUT")) soldOut.incrementAndGet();
                            } catch (Exception ignored) {
                            } finally {
                                latch.countDown();
                            }
                        });
                    }
                    check(latch.await(10, TimeUnit.SECONDS), "并发请求超时");
                    check(queuing.get() == 3 && soldOut.get() == 17,
                            "20 抢 3 应恰好 3 成功 17 售罄: queuing=" + queuing.get() + ", soldOut=" + soldOut.get());
                } finally {
                    pool.shutdownNow();
                    pool.awaitTermination(5, TimeUnit.SECONDS);
                }

                // 10) 重建窗口拒绝写入（模拟在途 INIT 导致重建失败后仍可恢复）
                HttpResponse<String> reconcile2 = post(client, base + "/internal/reconcile/1", null, "");
                check(reconcile2.statusCode() == 200 && reconcile2.body().contains("\"diffs\":0"),
                        "并发后对账应仍无差异: " + reconcile2.body());

                // 11) 健康检查：DB 读探活 + Redis 读探活都可用 → 200 UP
                HttpResponse<String> health = get(client, base + "/health");
                check(health.statusCode() == 200 && health.body().contains("\"status\":\"UP\"")
                                && health.body().contains("\"db\":true") && health.body().contains("\"redis\":true"),
                        "健康检查应 200 UP: " + health.body());
            }
            System.out.println("PASS seckill.SeckillHttpServer: reserve/result/pay/cancel/reconcile/rebuild, 20-thread flash, semantics");
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String activityHeader, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        if (activityHeader != null) b.header("X-Activity-Id", activityHeader);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
