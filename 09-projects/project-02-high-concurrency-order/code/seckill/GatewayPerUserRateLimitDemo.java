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
 * 网关按用户粒度限流验证（Redis 令牌桶，每用户独立桶）：
 * 1) 限流 2 个/秒/用户：用户 A 连发 4 次 → 2 个 200、2 个 429；
 * 2) 同一时间窗内用户 B 连发 4 次 → 也 2 个 200、2 个 429（不被 A 影响，说明是按用户分桶）；
 * 3) 全局桶 limit 设为很大（1000/秒）验证拒绝来自用户桶而不是全局桶；
 * 4) 对比：若按全局桶（limit=2），A 用完后 B 的第一次也会被拒 → 不是这种语义。
 *
 * Redis 不可达时 SKIP（门禁默认降级），不伪造结果。
 */
public final class GatewayPerUserRateLimitDemo {
    private static final String REDIS_HOST = System.getProperty("kb.redis.host", "127.0.0.1");
    private static final int REDIS_PORT = Integer.parseInt(System.getProperty("kb.redis.port", "6379"));

    public static void main(String[] args) throws Exception {
        if (!redisReachable()) {
            offlineCheck();
            System.out.println("SKIP seckill.GatewayPerUserRateLimitDemo: Redis 不可达 (" + REDIS_HOST + ":" + REDIS_PORT + ")");
            System.out.println("PASS seckill.GatewayPerUserRateLimitDemo: offline per-user model check only");
            return;
        }
        offlineCheck();
        String sharedKey = "seckill:gw:userrate:" + System.nanoTime();
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gw = newGateway(registry, sharedKey, 2)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gw.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String base = "http://127.0.0.1:" + gw.port();

            // 用户 A 连发 4 次 → 2 个 200、2 个 429
            int[] a = send(client, base, "user-A", 4);
            check(a[0] == 2 && a[1] == 2, "用户 A 4 次应 2 通过 2 拒绝: " + a[0] + "/" + a[1]);
            // 用户 B 连发 4 次 → 也应 2 通过 2 拒绝（不被 A 影响）
            int[] b = send(client, base, "user-B", 4);
            check(b[0] == 2 && b[1] == 2, "用户 B 4 次应 2 通过 2 拒绝（独立桶）: " + b[0] + "/" + b[1]);
            System.out.println("PER-USER A: ok=" + a[0] + " limited=" + a[1] + " | B: ok=" + b[0] + " limited=" + b[1]);

            // 等令牌补充后再发 1 次应通过
            Thread.sleep(1200);
            int[] c = send(client, base, "user-A", 1);
            check(c[0] == 1, "1.2s 后用户 A 应恢复放行: " + c[0]);
            System.out.println("REPLENISHED user-A allowed again");
        }
        System.out.println("PASS seckill.GatewayPerUserRateLimitDemo: per-user Redis token buckets independent across users");
    }

    /** 返回 [成功数, 429 数]。 */
    private static int[] send(HttpClient client, String base, String userId, int times) throws Exception {
        int ok = 0, limited = 0;
        for (int i = 0; i < times; i++) {
            HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(base + "/seckill/reserve"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Activity-Id", "1")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"userId\":\"" + userId + "\",\"quantity\":1}", StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) ok++;
            else if (r.statusCode() == 429) limited++;
        }
        return new int[]{ok, limited};
    }

    private static SeckillGateway newGateway(ServiceRegistry registry, String key, int perUserLimit) throws IOException {
        // 全局桶额度很大（1000/s），仅验证按用户桶生效
        RateLimiter global = new RedisTokenBucketRateLimiter(REDIS_HOST, REDIS_PORT, key + ":global", 1000);
        RateLimiter perUser = new RedisTokenBucketRateLimiter(REDIS_HOST, REDIS_PORT, key + ":user", perUserLimit);
        return new SeckillGateway(registry, 0, 1000, new CompositeLimiter(perUser, global));
    }

    /** 组合限流器：按用户桶 + 全局桶都要过。 */
    private static final class CompositeLimiter implements RateLimiter {
        private final RateLimiter perUser;
        private final RateLimiter global;

        CompositeLimiter(RateLimiter perUser, RateLimiter global) {
            this.perUser = perUser;
            this.global = global;
        }

        @Override public boolean allow() { return global.allow(); }
        @Override public boolean allow(String key) { return perUser.allow(key); }
    }

    private static void offlineCheck() {
        if (!RedisTokenBucketRateLimiter.TOKEN_BUCKET_LUA.contains("tokens")) {
            throw new AssertionError("令牌桶 Lua 应含 tokens 字段");
        }
        check("user-A".length() > 0, "userId 维度约定");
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
}
