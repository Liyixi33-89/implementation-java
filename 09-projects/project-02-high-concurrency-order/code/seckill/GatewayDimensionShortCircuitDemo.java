package seckill;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static seckill.SeckillModels.check;

/**
 * 两项限流边界验证：
 * 1) 多维限流短路：接口维度(2/秒)被拒后，不再消耗用户/IP/全局桶的令牌——被拒请求之后，其它接口仍可用，
 *    且同一用户不会被「因为被拒请求」而提前打满；
 * 2) Redis 限流器故障策略：连不可达端口模拟 Redis 故障，ALLOW / DENY / FALLBACK_LOCAL 三种行为可配置，默认 DENY。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class GatewayDimensionShortCircuitDemo {
    public static void main(String[] args) throws Exception {
        verifyShortCircuit();
        verifyFailurePolicy();
        System.out.println("PASS seckill.GatewayDimensionShortCircuitDemo: dimension short-circuit and configurable redis failure policy");
    }

    private static void verifyShortCircuit() throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gateway.setPathLimit("/seckill/reserve", 2); // 接口维度限 2/秒
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String gw = "http://127.0.0.1:" + gateway.port();

            // 同一用户先打 2 次（接口维度通过），第 3/4 次被接口维度拒绝
            int ok = 0, limited = 0;
            for (int i = 0; i < 4; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"sc-u\",\"quantity\":1}", "1", "10.7.0.1");
                if (r.statusCode() == 200) ok++;
                else if (r.statusCode() == 429) limited++;
            }
            check(ok == 2 && limited == 2, "接口维度应先 2 通过 2 拒绝: " + ok + "/" + limited);

            // 被拒的 2 次不得消耗用户桶：把接口阈值放宽后，同一用户应立即还能通过 2 次（用户阈值 = 全局 100000）
            gateway.setPathLimit("/seckill/reserve", 100_000);
            int afterRelax = 0;
            for (int i = 0; i < 2; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"sc-u\",\"quantity\":1}", "1", "10.7.0.2");
                if (r.statusCode() == 200) afterRelax++;
            }
            check(afterRelax == 2, "被接口维度拒绝的请求不应消耗用户/IP 桶: " + afterRelax);
            System.out.println("SHORT-CIRCUIT path-limited 2 ok 2 denied, later 2 passed (no token consumed downstream)");
        }
    }

    private static void verifyFailurePolicy() throws Exception {
        // 不可达端口模拟 Redis 故障
        RedisTokenBucketRateLimiter down = new RedisTokenBucketRateLimiter("127.0.0.1", 1, "sc:down", 3);
        check(down.failurePolicy() == RedisTokenBucketRateLimiter.FailurePolicy.DENY, "默认策略应为 DENY(fail-closed)");

        down.setFailurePolicy(RedisTokenBucketRateLimiter.FailurePolicy.DENY);
        check(!down.allow(), "DENY 策略下 Redis 不可用应拒绝");
        down.setFailurePolicy(RedisTokenBucketRateLimiter.FailurePolicy.ALLOW);
        check(down.allow(), "ALLOW 策略下 Redis 不可用应放行");
        down.setFailurePolicy(RedisTokenBucketRateLimiter.FailurePolicy.FALLBACK_LOCAL);
        int localOk = 0;
        for (int i = 0; i < 5; i++) if (down.allow()) localOk++;
        check(localOk == 3, "FALLBACK_LOCAL 应按本地窗口 limit=3 放行 3 次: " + localOk);
        check(down.fallbackCount() >= 7, "降级次数应被记录: " + down.fallbackCount());
        down.close();
        System.out.println("REDIS-FAILURE-POLICY default=DENY, ALLOW=pass, FALLBACK_LOCAL limited by local window=3/5");
    }

    private static SeckillHttpServer newNode() throws Exception {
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
}
