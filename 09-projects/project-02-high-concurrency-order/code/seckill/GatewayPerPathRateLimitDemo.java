package seckill;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static seckill.SeckillModels.check;

/**
 * 网关按接口(path)维度限流验证：
 * 1) 给 /seckill/reserve 单独设阈值 3/秒（全局额度给足）；
 * 2) 同接口 8 个请求（不同用户、不同 IP）→ 恰好 3 个 200、5 个 429（与用户/IP 无关）；
 * 3) 带 query 与尾斜杠的路径（/seckill/reserve?x=1、/seckill/reserve/）归一化后与 /seckill/reserve 共享同一个桶，
 *    不能靠改 query 绕过限流；
 * 4) 1.2s 后令牌补充，该接口又能放行 3 次。
 *
 * 进程内运行（JDK HttpServer）；默认用本地窗口限流器，Redis 不可达也能跑。门禁默认直接执行。
 */
public final class GatewayPerPathRateLimitDemo {
    public static void main(String[] args) throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 1);
             SeckillHttpServer nodeA = newNode();
             SeckillGateway gateway = new SeckillGateway(registry, 0, 100_000)) {
            registry.start();
            nodeA.start();
            registry.register("A", "127.0.0.1", nodeA.port());
            gateway.setPathLimit("/seckill/reserve", 3); // 该接口限制 3/秒
            gateway.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String base = "http://127.0.0.1:" + gateway.port();

            // 1) 同接口 8 次（不同用户、不同 IP）→ 3 个 200、5 个 429
            int ok = 0, limited = 0;
            for (int i = 0; i < 8; i++) {
                HttpResponse<String> r = post(client, base + "/seckill/reserve",
                        "{\"userId\":\"pp-u" + i + "\",\"quantity\":1}", "1", "10.1.0." + i);
                if (r.statusCode() == 200) ok++;
                else if (r.statusCode() == 429) limited++;
            }
            check(ok == 3 && limited == 5, "同接口 8 次应 3 通过 5 拒绝: " + ok + "/" + limited);
            System.out.println("PATH-LIMIT /seckill/reserve ok=" + ok + " limited=" + limited);

            // 2) 归一化：带 query / 尾斜杠的同一路径仍在同一个桶（此时桶已空 → 429）
            HttpResponse<String> withQuery = post(client, base + "/seckill/reserve?from=app",
                    "{\"userId\":\"pp-q\",\"quantity\":1}", "1", "10.1.1.1");
            check(withQuery.statusCode() == 429, "带 query 的同路径不应绕过限流: " + withQuery.statusCode());
            HttpResponse<String> withSlash = post(client, base + "/seckill/reserve/",
                    "{\"userId\":\"pp-s\",\"quantity\":1}", "1", "10.1.1.2");
            check(withSlash.statusCode() == 429, "带尾斜杠的同路径不应绕过限流: " + withSlash.statusCode());
            System.out.println("PATH-NORMALIZE query/slash same bucket -> 429");

            // 3) 1.2s 后令牌补充 → 又能放行
            Thread.sleep(1200);
            int ok2 = 0;
            for (int i = 0; i < 3; i++) {
                HttpResponse<String> r = post(client, base + "/seckill/reserve",
                        "{\"userId\":\"pp-after" + i + "\",\"quantity\":1}", "1", "10.1.2." + i);
                if (r.statusCode() == 200) ok2++;
            }
            check(ok2 == 3, "1.2s 后应恢复放行 3 次: " + ok2);
            System.out.println("PATH-REPLENISHED after 1.2s ok=" + ok2);
        }
        System.out.println("PASS seckill.GatewayPerPathRateLimitDemo: per-path rate limit with query/slash normalization");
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
