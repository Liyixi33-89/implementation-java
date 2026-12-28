package seckill;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static seckill.SeckillModels.check;

/**
 * 网关安全边界与本地限流内存治理验证：
 * 1) 本地限流窗口 TTL 清理：大量不同 userId 的 key 过期后会被清理（localWindows 回落），不会无界增长；
 * 2) 身份来源：开启 requireAuthenticatedUser 后没有认证头 → 401；带 X-Authenticated-User → 200；
 *    请求体伪造的 userId 不能绕过（按认证身份限流）；
 * 3) IP 来源：默认不信任 X-Forwarded-For（伪造 IP 不能换桶）；配置可信代理后才解析 XFF。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class GatewaySecurityBoundaryDemo {
    public static void main(String[] args) throws Exception {
        verifyIdentityAndIp();
        verifyWindowCleanup();
        System.out.println("PASS seckill.GatewaySecurityBoundaryDemo: local window TTL cleanup, authenticated identity, trusted proxy only XFF");
    }

    private static void verifyIdentityAndIp() throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gateway.setRequireAuthenticatedUser(true);
            gateway.setRateLimitPerIp(3); // 认证 200 的请求会消耗 1 次 IP 桶，剩 2 次
            gateway.setTrustedProxies(); // 不信任任何转发头
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String gw = "http://127.0.0.1:" + gateway.port();

            // 1) 无认证头（仅请求体 userId）→ 401
            HttpResponse<String> unauth = post(client, gw + "/seckill/reserve",
                    "{\"userId\":\"fake-u\",\"quantity\":1}", null, null);
            check(unauth.statusCode() == 401, "强制认证下缺认证头应 401: " + unauth.statusCode());

            // 2) 带认证头 → 200
            HttpResponse<String> auth = post(client, gw + "/seckill/reserve",
                    "{\"userId\":\"fake-u\",\"quantity\":1}", "real-u", null);
            check(auth.statusCode() == 200, "带认证头应 200: " + auth.statusCode());

            // 3) 默认不信任 X-Forwarded-For：伪造 IP 不能换桶
            // IP 桶阈值 3/秒（按 remote 127.0.0.1 计数，401 在身份检查阶段返回不消耗）→
            // 步骤 2 已消耗 1 次，带 3 个不同伪造 IP 的请求只有前 2 个通过、第 3 个 429（若信任 XFF 则 3 个都会通过）
            int allowed = 0, limited = 0;
            for (int i = 0; i < 3; i++) {
                HttpResponse<String> r = post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"x\",\"quantity\":1}", "real-u-" + i, "10.9.9." + i);
                if (r.statusCode() == 200) allowed++;
                else if (r.statusCode() == 429) limited++;
            }
            check(allowed == 2 && limited == 1, "不信任 XFF 时伪造 IP 不能绕过 IP 桶: allowed=" + allowed + " limited=" + limited);
            String stats = get(client, gw + "/gateway/stats");
            check(stats.contains("\"untrustedForwarded\":") && !stats.contains("\"untrustedForwarded\":0"),
                    "应记录不可信转发头被忽略: " + stats);

            // 4) 配置可信代理后：来自 127.0.0.1 的 XFF 被采信（换 IP 换桶）
            gateway.setTrustedProxies("127.0.0.1");
            HttpResponse<String> trusted = post(client, gw + "/seckill/reserve",
                    "{\"userId\":\"x\",\"quantity\":1}", "real-u-z", "10.8.8.8");
            check(trusted.statusCode() == 200, "可信代理的 XFF 应换新 IP 桶放行: " + trusted.statusCode());
            System.out.println("IDENTITY-IP auth401/200 ok, untrustedForwarded counted, trusted proxy XFF accepted");
        }
    }

    private static void verifyWindowCleanup() throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gateway.start(); // 按用户阈值 = 全局 rateLimitPerSecond(100000)，便于大量不同用户打满本地窗口
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String gw = "http://127.0.0.1:" + gateway.port();
            // 2000 个不同用户各发 1 次 → 本地窗口记录 2000 条（远低于容量上限，验证 TTL 清理）
            for (int i = 0; i < 2000; i++) {
                post(client, gw + "/seckill/reserve",
                        "{\"userId\":\"win-u" + i + "\",\"quantity\":1}", "auth-win-" + i, null);
            }
            int afterBurst = gateway.localWindowEntryCount();
            check(afterBurst >= 1000, "突发后本地窗口应有大量记录: " + afterBurst);
            // 等 TTL（60s）不现实，这里用反射直接检查清理逻辑：手工把 lastSweep 置 0 并再发 1 次触发清理
            java.lang.reflect.Field f = SeckillGateway.class.getDeclaredField("lastSweepMs");
            f.setAccessible(true);
            f.setLong(gateway, 0L);
            // 把记录时间戳改成很久以前，模拟过期
            java.lang.reflect.Field uw = SeckillGateway.class.getDeclaredField("userWindows");
            uw.setAccessible(true);
            @SuppressWarnings("unchecked")
            var map = (java.util.Map<String, long[]>) uw.get(gateway);
            synchronized (map) {
                for (long[] w : map.values()) w[2] = 0L; // lastSeen 设为 0（远古）
            }
            f.setLong(gateway, 0L);
            post(client, gw + "/seckill/reserve",
                    "{\"userId\":\"win-trigger\",\"quantity\":1}", "auth-trigger", null);
            int afterSweep = gateway.localWindowEntryCount();
            check(afterSweep < afterBurst, "过期记录应被清理: before=" + afterBurst + " after=" + afterSweep);
            System.out.println("WINDOW-CLEANUP entries " + afterBurst + " -> " + afterSweep + " after TTL sweep");
        }
    }

    private static SeckillHttpServer newNode() throws Exception {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 100_000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String authUser, String xff)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .header("X-Activity-Id", "1")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (authUser != null) b.header("X-Authenticated-User", authUser);
        if (xff != null) b.header("X-Forwarded-For", xff);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }
}
