import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public final class HttpDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Order(int id, String user, String sku, int qty) {}

    static final class OrderApi {
        final Map<Integer, Order> orders = new ConcurrentHashMap<>();
        final Map<String, Integer> idempotency = new ConcurrentHashMap<>();
        final AtomicInteger sequence = new AtomicInteger();

        void handle(HttpExchange exchange) throws IOException {
            try {
                String user = exchange.getRequestHeaders().getFirst("X-User");
                if (user == null || user.isBlank()) {
                    send(exchange, 401, "code=UNAUTHORIZED");
                    return;
                }
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getPath();
                String tail = path.substring("/orders".length());
                if (tail.isEmpty() || "/".equals(tail)) {
                    if ("GET".equals(method)) list(exchange, user);
                    else if ("POST".equals(method)) create(exchange, user);
                    else send(exchange, 405, "code=METHOD_NOT_ALLOWED");
                    return;
                }
                int id;
                try {
                    id = Integer.parseInt(tail.startsWith("/") ? tail.substring(1) : tail);
                } catch (NumberFormatException invalid) {
                    send(exchange, 400, "code=INVALID_ID");
                    return;
                }
                switch (method) {
                    case "GET" -> get(exchange, user, id);
                    case "PUT" -> update(exchange, user, id);
                    case "DELETE" -> delete(exchange, user, id);
                    default -> send(exchange, 405, "code=METHOD_NOT_ALLOWED");
                }
            } catch (RuntimeException unexpected) {
                send(exchange, 500, "code=INTERNAL");
            }
        }

        void list(HttpExchange exchange, String user) throws IOException {
            int page = 1;
            int size = 10;
            String query = exchange.getRequestURI().getQuery();
            if (query != null && !query.isBlank()) {
                for (String pair : query.split("&")) {
                    String[] kv = pair.split("=", 2);
                    if (kv.length != 2) continue;
                    try {
                        if ("page".equals(kv[0])) page = Integer.parseInt(kv[1]);
                        else if ("size".equals(kv[0])) size = Integer.parseInt(kv[1]);
                    } catch (NumberFormatException ignored) {
                        send(exchange, 400, "code=INVALID_PAGE");
                        return;
                    }
                }
            }
            if (page < 1 || size < 1 || size > 100) {
                send(exchange, 400, "code=INVALID_PAGE");
                return;
            }
            List<Order> mine = orders.values().stream()
                    .filter(o -> o.user().equals(user))
                    .sorted(Comparator.comparingInt(Order::id))
                    .toList();
            int from = Math.min(mine.size(), (page - 1) * size);
            int to = Math.min(mine.size(), from + size);
            String ids = mine.subList(from, to).stream().map(o -> String.valueOf(o.id()))
                    .collect(Collectors.joining(","));
            send(exchange, 200, "page=" + page + ";size=" + size + ";total=" + mine.size() + ";ids=" + ids);
        }

        void create(HttpExchange exchange, String user) throws IOException {
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if (key == null || key.isBlank()) {
                send(exchange, 400, "code=MISSING_IDEMPOTENCY_KEY");
                return;
            }
            Integer previous = idempotency.get(key);
            if (previous != null) {
                send(exchange, 200, "id=" + previous + ";replay=true");
                return;
            }
            Map<String, String> body = parseBody(exchange);
            String sku = body.get("sku");
            int qty;
            try {
                qty = Integer.parseInt(body.getOrDefault("qty", ""));
            } catch (NumberFormatException e) {
                qty = 0;
            }
            if (sku == null || sku.isBlank() || qty < 1 || qty > 5) {
                send(exchange, 400, "code=INVALID_ARGUMENT");
                return;
            }
            int id = sequence.incrementAndGet();
            orders.put(id, new Order(id, user, sku, qty));
            idempotency.put(key, id);
            send(exchange, 201, "id=" + id + ";replay=false");
        }

        void get(HttpExchange exchange, String user, int id) throws IOException {
            Order order = orders.get(id);
            if (order == null) {
                send(exchange, 404, "code=NOT_FOUND");
                return;
            }
            if (!order.user().equals(user)) {
                send(exchange, 403, "code=FORBIDDEN");
                return;
            }
            send(exchange, 200, "id=" + order.id() + ";sku=" + order.sku() + ";qty=" + order.qty());
        }

        void update(HttpExchange exchange, String user, int id) throws IOException {
            Order order = orders.get(id);
            if (order == null) {
                send(exchange, 404, "code=NOT_FOUND");
                return;
            }
            if (!order.user().equals(user)) {
                send(exchange, 403, "code=FORBIDDEN");
                return;
            }
            Map<String, String> body = parseBody(exchange);
            int qty;
            try {
                qty = Integer.parseInt(body.getOrDefault("qty", ""));
            } catch (NumberFormatException e) {
                qty = 0;
            }
            if (qty < 1 || qty > 5) {
                send(exchange, 400, "code=INVALID_ARGUMENT");
                return;
            }
            orders.put(id, new Order(id, user, order.sku(), qty));
            send(exchange, 200, "id=" + id + ";qty=" + qty);
        }

        void delete(HttpExchange exchange, String user, int id) throws IOException {
            Order order = orders.get(id);
            if (order == null) {
                sendNoContent(exchange); // 幂等删除：已不存在仍返回 204
                return;
            }
            if (!order.user().equals(user)) {
                send(exchange, 403, "code=FORBIDDEN");
                return;
            }
            orders.remove(id);
            sendNoContent(exchange);
        }

        Map<String, String> parseBody(HttpExchange exchange) throws IOException {
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> body = new ConcurrentHashMap<>();
            for (String pair : raw.split(";")) {
                String[] kv = pair.split("=", 2);
                if (kv.length == 2) body.put(kv[0].trim(), kv[1].trim());
            }
            return body;
        }

        void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        void sendNoContent(HttpExchange exchange) throws IOException {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        }
    }

    static HttpResponse<String> call(HttpClient client, String base, String method, String path,
                                     String user, Map<String, String> headers, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(3));
        if (user != null) builder.header("X-User", user);
        headers.forEach(builder::header);
        if ("GET".equals(method) || "DELETE".equals(method)) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public static void main(String[] args) throws Exception {
        OrderApi api = new OrderApi();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/orders", api::handle);
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        HttpClient client = HttpClient.newBuilder()
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        try {
            check(call(client, base, "GET", "/orders", null, Map.of(), "").statusCode() == 401,
                    "缺少身份应 401");
            HttpResponse<String> created = call(client, base, "POST", "/orders", "alice",
                    Map.of("Idempotency-Key", "k1"), "sku=book;qty=2");
            check(created.statusCode() == 201 && created.body().contains("id=1"), "创建订单失败: " + created.body());
            HttpResponse<String> replay = call(client, base, "POST", "/orders", "alice",
                    Map.of("Idempotency-Key", "k1"), "sku=book;qty=2");
            check(replay.statusCode() == 200 && replay.body().contains("id=1;replay=true"), "幂等重放错误");
            check(api.orders.size() == 1, "幂等重放不应新增订单");

            check(call(client, base, "GET", "/orders/1", "bob", Map.of(), "").statusCode() == 403,
                    "越权访问应 403");
            check(call(client, base, "GET", "/orders/999", "alice", Map.of(), "").statusCode() == 404,
                    "不存在应 404");
            check(call(client, base, "GET", "/orders?page=1&size=1000", "alice", Map.of(), "").statusCode() == 400,
                    "分页越界应 400");

            HttpResponse<String> put1 = call(client, base, "PUT", "/orders/1", "alice", Map.of(), "qty=3");
            HttpResponse<String> put2 = call(client, base, "PUT", "/orders/1", "alice", Map.of(), "qty=3");
            check(put1.statusCode() == 200 && put2.statusCode() == 200, "PUT 应幂等");
            check(call(client, base, "GET", "/orders/1", "alice", Map.of(), "").body().contains("qty=3"),
                    "更新未生效");
            check(call(client, base, "PUT", "/orders/1", "bob", Map.of(), "qty=1").statusCode() == 403,
                    "越权更新应 403");

            check(call(client, base, "POST", "/orders", "alice", Map.of(), "sku=book;qty=1").statusCode() == 400,
                    "缺幂等键应 400");
            check(call(client, base, "POST", "/orders", "alice", Map.of("Idempotency-Key", "k2"), "sku=book;qty=9")
                    .statusCode() == 400, "非法数量应 400");
            call(client, base, "POST", "/orders", "alice", Map.of("Idempotency-Key", "k3"), "sku=pen;qty=1");
            call(client, base, "POST", "/orders", "alice", Map.of("Idempotency-Key", "k4"), "sku=pen;qty=1");
            HttpResponse<String> page = call(client, base, "GET", "/orders?page=1&size=2", "alice", Map.of(), "");
            check(page.statusCode() == 200 && page.body().contains("total=3") && page.body().contains("size=2"),
                    "分页结果错误: " + page.body());

            check(call(client, base, "DELETE", "/orders/1", "alice", Map.of(), "").statusCode() == 204,
                    "删除应 204");
            check(call(client, base, "GET", "/orders/1", "alice", Map.of(), "").statusCode() == 404,
                    "删除后应 404");
            check(call(client, base, "DELETE", "/orders/1", "alice", Map.of(), "").statusCode() == 204,
                    "重复删除应幂等 204");
        } finally {
            server.stop(0);
        }
        System.out.println("PASS HttpDemo: 401/403, idempotent POST/PUT/DELETE, pagination boundary, protocol status");
    }
}