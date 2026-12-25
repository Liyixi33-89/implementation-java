package seckill;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static seckill.SeckillModels.*;

/**
 * 服务发现 + 健康检查驱动摘除/恢复 验证：
 * 1) 起 2 个 SeckillHttpServer 节点（内存替身库存，独立端口）并注册到 ServiceRegistry；
 * 2) GET /registry/nodes → 返回 2 个健康节点；
 * 3) 杀掉节点 A → 注册中心后台 /health 探测失败 → 连续失败达阈值 → 摘除（只返回节点 B）；
 * 4) 客户端只向健康节点发请求（全部成功，不打到 DOWN 节点）；
 * 5) 节点 A 重启 → /health 恢复 → 自动回 UP（重新回到健康列表）。
 *
 * 纯进程内（JDK HttpServer），不依赖外部中间件；门禁默认直接运行。
 */
public final class ServiceDiscoveryDemo {
    public static void main(String[] args) throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 2);
             SeckillHttpServer a = newNode();
             SeckillHttpServer b = newNode()) {
            registry.setProbeIntervalMs(100);
            registry.start();
            String reg = "http://127.0.0.1:" + registry.port();
            a.start();
            b.start();
            String nodeA = "http://127.0.0.1:" + a.port();
            String nodeB = "http://127.0.0.1:" + b.port();

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            post(client, reg + "/registry/register", "{\"id\":\"A\",\"host\":\"127.0.0.1\",\"port\":" + a.port() + "}");
            post(client, reg + "/registry/register", "{\"id\":\"B\",\"host\":\"127.0.0.1\",\"port\":" + b.port() + "}");

            // 1) 两个都健康
            waitUntil(() -> countNodes(client, reg) == 2, 5000, "应发现 2 个健康节点");
            System.out.println("DISCOVERY nodes=" + countNodes(client, reg));

            // 2) 杀 A → 健康检查失败 → 摘除（只剩 B）
            a.close();
            waitUntil(() -> countNodes(client, reg) == 1, 8000, "A 应被摘除只剩 B");
            System.out.println("AFTER-A-DOWN nodes=" + countNodes(client, reg));

            // 3) 客户端只打健康节点：全部成功
            AtomicInteger ok = new AtomicInteger();
            AtomicInteger fail = new AtomicInteger();
            for (int i = 0; i < 10; i++) {
                String target = resolveHealthy(client, reg).get(i % Math.max(1, countNodes(client, reg)));
                HttpResponse<String> r = post(client, target + "/seckill/reserve",
                        "{\"userId\":\"sd-" + i + "\",\"quantity\":1}", "1");
                if (r.statusCode() == 200) ok.incrementAndGet(); else fail.incrementAndGet();
            }
            check(ok.get() == 10 && fail.get() == 0, "只打健康节点应 10/10 成功: ok=" + ok.get() + " fail=" + fail.get());
            System.out.println("HEALTHY-ONLY requests ok=10 fail=0");

            // 4) A 重启 → 恢复
            SeckillHttpServer a2 = newNode();
            a2.start();
            try {
                post(client, reg + "/registry/register", "{\"id\":\"A\",\"host\":\"127.0.0.1\",\"port\":" + a2.port() + "}");
                waitUntil(() -> countNodes(client, reg) == 2, 8000, "A 恢复后应回到 2 个健康节点");
                System.out.println("AFTER-A-RECOVER nodes=" + countNodes(client, reg));
                // 主动下线 B（deregister）→ 只剩 A
                post(client, reg + "/registry/deregister", "{\"id\":\"B\"}");
                waitUntil(() -> countNodes(client, reg) == 1, 5000, "B 主动下线后应只剩 A");
                System.out.println("AFTER-B-DEREGISTER nodes=" + countNodes(client, reg));
            } finally {
                a2.close();
            }
        }
        System.out.println("PASS seckill.ServiceDiscoveryDemo: register -> health probe -> auto evict -> healthy-only routing -> recover -> deregister");
    }

    private static SeckillHttpServer newNode() throws IOException {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 1000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs, String message)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try { if (cond.getAsBoolean()) return; } catch (RuntimeException ignored) { }
            Thread.sleep(150);
        }
        throw new AssertionError(message);
    }

    private static int countNodes(HttpClient client, String reg) {
        try {
            HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(reg + "/registry/nodes"))
                    .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
            String body = r.body();
            int count = 0;
            int i = 0;
            while ((i = body.indexOf("\"id\":", i)) >= 0) { count++; i += 5; }
            return count;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static List<String> resolveHealthy(HttpClient client, String reg) {
        try {
            HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(reg + "/registry/nodes"))
                    .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
            List<String> urls = new ArrayList<>();
            String body = r.body();
            int i = 0;
            while ((i = body.indexOf("\"host\":\"", i)) >= 0) {
                int s = i + "\"host\":\"".length();
                int e = body.indexOf('"', s);
                String host = body.substring(s, e);
                int pKey = body.indexOf("\"port\":", e);
                int pStart = pKey + "\"port\":".length();
                int pEnd = pStart;
                while (pEnd < body.length() && Character.isDigit(body.charAt(pEnd))) pEnd++;
                urls.add("http://" + host + ":" + body.substring(pStart, pEnd));
                i = pEnd;
            }
            return urls;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body) throws Exception {
        return post(client, url, body, null);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String activityId)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (activityId != null) b.header("X-Activity-Id", activityId);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
