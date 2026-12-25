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
 * 两项收尾验证：
 * 1) 按业务 key（活动 id）维度限流：活动 500 单独限 2/秒（其他活动不受限）；
 *    活动 500 连发 4 次（不同用户、不同 IP）→ 2 通过 2 拒绝；活动 501 同期 4 次 → 全部通过（互不影响）。
 * 2) 订阅缓存与注册中心健康状态的强制一致性：网关开 strictConsistency，watcher 缓存过期（停止接收推送）
 *    后从注册中心下线一个节点 → 网关发现缓存(2) ≠ 注册中心(1) → 以注册中心为准并计入 cacheMismatches。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class GatewayActivityLimitAndConsistencyDemo {
    public static void main(String[] args) throws Exception {
        verifyActivityLimit();
        verifyStrictConsistency();
        System.out.println("PASS seckill.GatewayActivityLimitAndConsistencyDemo: per-activity limit + strict cache consistency");
    }

    private static void verifyActivityLimit() throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode(500L);
             SeckillHttpServer nodeB = newNode(501L);
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.start();
            nodeA.start();
            nodeB.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            registry.register("B", "127.0.0.1", nodeB.port());
            gateway.setActivityLimit(500L, 2); // 活动 500 单独限 2/秒
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String gw = "http://127.0.0.1:" + gateway.port();

            int ok500 = 0, lim500 = 0;
            for (int i = 0; i < 4; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve", "500",
                        "{\"userId\":\"act-u" + i + "\",\"quantity\":1}", "10.2.0." + i);
                if (r.statusCode() == 200) ok500++;
                else if (r.statusCode() == 429) lim500++;
            }
            check(ok500 == 2 && lim500 == 2, "活动 500 4 次应 2 通过 2 拒绝: " + ok500 + "/" + lim500);

            int ok501 = 0;
            for (int i = 0; i < 4; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve", "501",
                        "{\"userId\":\"act2-u" + i + "\",\"quantity\":1}", "10.2.1." + i);
                if (r.statusCode() == 200) ok501++;
            }
            check(ok501 == 4, "活动 501 不应被活动 500 限流影响: " + ok501);
            System.out.println("ACTIVITY-LIMIT 500 -> ok=" + ok500 + " limited=" + lim500 + " | 501 ok=" + ok501);
        }
    }

    private static void verifyStrictConsistency() throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode(1L);
             SeckillHttpServer nodeB = newNode(1L);
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.setProbeIntervalMs(100);
            registry.start();
            nodeA.start();
            nodeB.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            registry.register("B", "127.0.0.1", nodeB.port());
            gateway.start();
            String regBase = "http://127.0.0.1:" + registry.port();
            String gw = "http://127.0.0.1:" + gateway.port();

            RegistryWatcher watcher = new RegistryWatcher(regBase);
            gateway.setWatcher(watcher);
            watcher.start();
            waitUntil(() -> watcher.hasSnapshot() && watcher.healthyNodes().size() == 2, 5000, "watcher 应缓存 2 个节点");

            // 让缓存过期：断开 watcher（不再收推送），再从注册中心下线 B
            watcher.close();
            registry.deregister("B");
            waitUntil(() -> registry.healthyNodes().size() == 1, 3000, "注册中心应只剩 A");
            check(watcher.healthyNodes().size() == 2, "watcher 缓存应仍是旧的 2 个节点（已停止更新）");

            // 开严格一致性前：网关直接用过期缓存（可能路由到已下线的 B）
            gateway.setStrictConsistency(false);
            int before = gateway.cacheMismatches();
            HttpResponse<String> routed = post(client(gateway), gw + "/seckill/reserve", "1",
                    "{\"userId\":\"cons-1\",\"quantity\":1}", null);
            check(routed.statusCode() == 200 || routed.statusCode() == 502, "旧缓存下请求应被处理: " + routed.statusCode());
            System.out.println("CONSISTENCY strict=off cacheMismatches=" + gateway.cacheMismatches());

            // 开严格一致性：以注册中心为准（只剩 A），并计入不一致
            gateway.setStrictConsistency(true);
            for (int i = 0; i < 3; i++) {
                HttpResponse<String> r = post(client(gateway), gw + "/seckill/reserve", "1",
                        "{\"userId\":\"cons-2-" + i + "\",\"quantity\":1}", null);
                check(r.statusCode() == 200, "严格一致性下应全部路由到健康节点 A: " + r.statusCode());
            }
            check(gateway.cacheMismatches() > before,
                    "严格一致性应检测到缓存不一致: before=" + before + " after=" + gateway.cacheMismatches());
            System.out.println("CONSISTENCY strict=on cacheMismatches=" + gateway.cacheMismatches());
        }
    }

    private static HttpClient client(SeckillGateway g) {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    private static SeckillHttpServer newNode(long activityId) throws Exception {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(activityId, 10_000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String activityId, String body, String ip)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .header("X-Activity-Id", activityId)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (ip != null) b.header("X-Forwarded-For", ip);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs, String message)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try { if (cond.getAsBoolean()) return; } catch (RuntimeException ignored) { }
            Thread.sleep(100);
        }
        throw new AssertionError(message);
    }
}
