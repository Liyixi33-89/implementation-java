package seckill;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static seckill.SeckillModels.check;

/**
 * 网关层集成验证（客户端只打网关，网关做服务发现路由 + 限流 + 故障切换）：
 * 1) 起 2 个秒杀节点 A/B + 注册中心 + 网关；
 * 2) 客户端只打网关 → 请求被轮询路由到 A/B（X-Routed-To 头可观测）；
 * 3) 杀掉 A → 注册中心摘除 A → 网关只路由到 B，请求仍成功；
 * 4) 限流：网关设低限流 → 超限请求返回 429（网关层挡掉，不打后端）。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class GatewayDemo {
    public static void main(String[] args) throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 2);
             SeckillHttpServer a = newNode();
             SeckillHttpServer b = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.setProbeIntervalMs(100);
            registry.start();
            a.start();
            b.start();
            register(registry, "A", a.port());
            register(registry, "B", b.port());

            String gw = "http://127.0.0.1:" + gateway.port();
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

            // 1) 轮询路由：请求应分布到 A 和 B
            for (int i = 0; i < 6; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"gw-" + i + "\",\"quantity\":1}", "1");
                check(r.statusCode() == 200, "网关请求应 200: " + r.statusCode() + " " + r.body());
            }
            String stats = get(client, gw + "/gateway/stats");
            check(stats.contains("\"A\":") && stats.contains("\"B\":"), "请求应轮询路由到 A/B: " + stats);
            System.out.println("GW-ROUTE stats=" + stats);

            // 2) 杀 A → 摘除后网关只路由到 B，请求仍成功
            a.close();
            waitUntil(() -> registry.healthyNodes().size() == 1, 8000, "A 应被摘除只剩 B");
            for (int i = 0; i < 4; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"gw2-" + i + "\",\"quantity\":1}", "1");
                check(r.statusCode() == 200, "摘除 A 后网关请求应仍 200: " + r.statusCode());
            }
            String stats2 = get(client, gw + "/gateway/stats");
            check(stats2.contains("\"B\":"), "应全部路由到 B: " + stats2);
            System.out.println("GW-AFTER-A-DOWN stats=" + stats2);
        }

        // 3) 限流：网关限流 3 次/秒 → 第 4 次起 429
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer a = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 3)) {
            registry.setProbeIntervalMs(100);
            registry.start();
            a.start();
            register(registry, "A", a.port());
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String gw = "http://127.0.0.1:" + gateway.port();
            int ok = 0, limited = 0;
            for (int i = 0; i < 8; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"rl-" + i + "\",\"quantity\":1}", "1");
                if (r.statusCode() == 200) ok++;
                else if (r.statusCode() == 429) limited++;
            }
            check(ok == 3 && limited == 5, "网关限流 3/秒 应 3 成功 5 个 429: ok=" + ok + " limited=" + limited);
            String stats = get(client, gw + "/gateway/stats");
            check(stats.contains("\"rateLimited\":5"), "限流计数应为 5: " + stats);
            System.out.println("GW-RATE-LIMIT ok=" + ok + " limited=" + limited);
        }
        System.out.println("PASS seckill.GatewayDemo: gateway routing via registry, failover on node down, gateway rate limit 429");
    }

    private static SeckillHttpServer newNode() throws IOException {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 1000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static void register(ServiceRegistry registry, String id, int port) {
        registry.register(id, "127.0.0.1", port);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String activityId)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (activityId != null) b.header("X-Activity-Id", activityId);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs, String message)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try { if (cond.getAsBoolean()) return; } catch (RuntimeException ignored) { }
            Thread.sleep(120);
        }
        throw new AssertionError(message);
    }
}
