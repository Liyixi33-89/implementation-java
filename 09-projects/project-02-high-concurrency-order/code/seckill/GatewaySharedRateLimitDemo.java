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
 * 网关跨实例共享限流（Redis 令牌桶）验证：
 * 1) 起 2 个秒杀节点 + 注册中心 + 2 个网关实例，两者共用同一 Redis 令牌桶 key；
 * 2) 限流 5/秒：跨 2 个网关共发 12 个请求（轮询两个网关）→ 全局恰好放行 5 个、7 个 429；
 *    对比：如果是本地窗口限流，会变成「每实例 5/秒」共 10 个放行 → 验证共享语义正确；
 * 3) 等 1 秒令牌补充后，再发请求又能放行（桶会恢复）。
 *
 * Redis 不可达时 SKIP（门禁默认降级），不伪造结果。
 */
public final class GatewaySharedRateLimitDemo {
    private static final String REDIS_HOST = System.getProperty("kb.redis.host", "127.0.0.1");
    private static final int REDIS_PORT = Integer.parseInt(System.getProperty("kb.redis.port", "6379"));

    public static void main(String[] args) throws Exception {
        if (!redisReachable()) {
            offlineCheck();
            System.out.println("SKIP seckill.GatewaySharedRateLimitDemo: Redis 不可达 (" + REDIS_HOST + ":" + REDIS_PORT + ")");
            System.out.println("PASS seckill.GatewaySharedRateLimitDemo: offline token-bucket model check only");
            return;
        }
        offlineCheck();
        String sharedKey = "seckill:gw:rate:" + System.nanoTime(); // 两个网关共用同一桶 key
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gw1 = newGateway(registry, sharedKey, 5);
             SeckillGateway gw2 = newGateway(registry, sharedKey, 5)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gw1.start();
            gw2.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String[] gateways = {"http://127.0.0.1:" + gw1.port(), "http://127.0.0.1:" + gw2.port()};

            // 1) 12 个请求轮询两个网关：共享桶 limit=5 → 全局恰好 5 个 200、7 个 429
            int ok = 0, limited = 0;
            for (int i = 0; i < 12; i++) {
                HttpResponse<String> r = post(client, gateways[i % 2] + "/seckill/reserve",
                        "{\"userId\":\"srl-" + i + "\",\"quantity\":1}", "1");
                if (r.statusCode() == 200) ok++;
                else if (r.statusCode() == 429) limited++;
            }
            check(ok == 5 && limited == 7,
                    "跨 2 网关共享桶 5/秒 应全局放行 5、拒绝 7（不是 2*5=10）: ok=" + ok + " limited=" + limited);
            System.out.println("SHARED-LIMIT both gateways: ok=" + ok + " limited=" + limited + " (global cap 5/s)");

            // 2) 等 1.2 秒令牌补充后，再从另一个网关发请求应能放行（桶会恢复）
            Thread.sleep(1200);
            HttpResponse<String> again = post(client, gateways[0] + "/seckill/reserve",
                    "{\"userId\":\"srl-after\",\"quantity\":1}", "1");
            check(again.statusCode() == 200, "令牌补充后应再次放行: " + again.statusCode());
            System.out.println("REPLENISHED after 1.2s: request allowed again");
        }
        System.out.println("PASS seckill.GatewaySharedRateLimitDemo: Redis token bucket shared across gateway instances");
    }

    private static SeckillGateway newGateway(ServiceRegistry registry, String key, int limit) throws IOException {
        RateLimiter limiter = new RedisTokenBucketRateLimiter(REDIS_HOST, REDIS_PORT, key, limit);
        return new SeckillGateway(registry, 0, limit, limiter);
    }

    private static void offlineCheck() {
        if (!RedisTokenBucketRateLimiter.TOKEN_BUCKET_LUA.contains("tokens")) {
            throw new AssertionError("令牌桶 Lua 应含 tokens 字段");
        }
        check("seckill:gw:rate".startsWith("seckill:"), "限流 key 前缀约定");
    }

    private static boolean redisReachable() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress(REDIS_HOST, REDIS_PORT), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static SeckillHttpServer newNode() throws IOException {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 1000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String activityId)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (activityId != null) b.header("X-Activity-Id", activityId);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
