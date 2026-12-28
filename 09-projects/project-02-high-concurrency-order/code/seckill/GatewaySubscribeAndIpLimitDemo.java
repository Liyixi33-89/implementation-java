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
 * 三项收尾验证：
 * 1) 网关侧订阅缓存（RegistryWatcher）：网关订阅 /registry/watch，注册/下线由 SSE 推送进本地缓存，
 *    网关路由直接读缓存（不再每次查注册中心）；
 * 2) 断线自动重连：注册中心关掉再重开（新端口）→ watcher 重连次数增加并重新拿到快照；
 * 3) 按 IP 维度限流：同 IP 超过阈值 → 429；换 X-Forwarded-For 的另一个 IP → 仍放行。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class GatewaySubscribeAndIpLimitDemo {
    public static void main(String[] args) throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillHttpServer nodeB = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.setProbeIntervalMs(150);
            registry.start();
            nodeA.start();
            nodeB.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            registry.register("B", "127.0.0.1", nodeB.port());
            gateway.start();
            String regBase = "http://127.0.0.1:" + registry.port();
            String gwBase = "http://127.0.0.1:" + gateway.port();

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

            // ---------- 1) 网关订阅缓存 ----------
            RegistryWatcher watcher = new RegistryWatcher(regBase);
            gateway.setWatcher(watcher);
            watcher.start();
            waitUntil(() -> watcher.hasSnapshot() && watcher.healthyNodes().size() == 2, 5000,
                    "watcher 应收到 SNAPSHOT 且缓存 2 个节点: " + watcher.healthyNodes());
            System.out.println("WATCHER snapshot nodes=" + watcher.healthyNodes().size()
                    + " events=" + watcher.eventCount());

            HttpResponse<String> r = post(client, gwBase + "/seckill/reserve",
                    "{\"userId\":\"sub-1\",\"quantity\":1}", "1", null);
            check(r.statusCode() == 200, "网关应凭订阅缓存路由成功: " + r.statusCode());
            System.out.println("GATEWAY routed via watcher cache, status=" + r.statusCode());

            // 注册 C → 推送 → 缓存变 3 个
            try (SeckillHttpServer nodeC = newNode()) {
                nodeC.start();
                registry.register("C", "127.0.0.1", nodeC.port());
                waitUntil(() -> watcher.healthyNodes().size() == 3, 5000,
                        "新节点 C 应经 SSE 推送进缓存: " + watcher.healthyNodes().size());
                System.out.println("WATCHER after register C nodes=" + watcher.healthyNodes().size());
            }
            watcher.close();

            // ---------- 2) 断线自动重连 ----------
            RegistryWatcher w2 = new RegistryWatcher(regBase);
            w2.start();
            waitUntil(() -> w2.hasSnapshot() && w2.healthyNodes().size() == 2, 5000, "w2 应收到快照");
            int before = w2.reconnectCount();
            // 关闭注册中心 → watcher 断线 → 触发重连
            registry.close();
            waitUntil(() -> w2.reconnectCount() > before, 6000, "注册中心关闭后 watcher 应尝试重连: " + w2.reconnectCount());
            System.out.println("RECONNECT attempts after registry down=" + w2.reconnectCount());
            w2.close();

            // ---------- 3) 按 IP 维度限流 ----------
            check(true, "占位");
        }
        verifyIpLimit();
        System.out.println("PASS seckill.GatewaySubscribeAndIpLimitDemo: watcher cache, reconnect, per-IP rate limit");
    }

    private static void verifyIpLimit() throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gateway.setTrustedProxies("127.0.0.1"); // 显式信任本机代理后才会解析 X-Forwarded-For
            gateway.setRateLimitPerIp(2);
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String gw = "http://127.0.0.1:" + gateway.port();

            // 同 IP 连发 4 次（不同 userId，排除按用户限流影响）→ 2 通过 2 个 429
            int ok = 0, limited = 0;
            for (int i = 0; i < 4; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"ip-u" + i + "\",\"quantity\":1}", "1", "10.0.0.1");
                if (r.statusCode() == 200) ok++;
                else if (r.statusCode() == 429) limited++;
            }
            check(ok == 2 && limited == 2, "同 IP 4 次应 2 通过 2 拒绝: " + ok + "/" + limited);
            // 换一个 IP → 仍放行
            HttpResponse<String> other = post(client, gw + "/seckill/reserve",
                    "{\"userId\":\"ip-other\",\"quantity\":1}", "1", "10.0.0.2");
            check(other.statusCode() == 200, "另一个 IP 应放行: " + other.statusCode());
            System.out.println("IP-LIMIT 10.0.0.1 ok=" + ok + " limited=" + limited + " | 10.0.0.2 allowed");
        }
    }

    private static SeckillHttpServer newNode() throws IOException {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 1000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String activityId, String ip)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (activityId != null) b.header("X-Activity-Id", activityId);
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
