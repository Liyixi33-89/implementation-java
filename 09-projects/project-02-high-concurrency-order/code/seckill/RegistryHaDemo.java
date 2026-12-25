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

import static seckill.SeckillModels.check;

/**
 * 注册中心高可用（多实例 + 互相同步）验证：
 * 1) 起 2 个 ServiceRegistry（R1/R2），互相 setPeers；起 2 个秒杀节点 A/B；
 * 2) 向 R1 注册 A → R1 同步到 R2（两侧 /registry/nodes 都可见 A）；
 * 3) 向 R2 注册 B → R2 同步到 R1（两侧都可见 A+B），验证无环（不会重复转发爆炸）；
 * 4) 关掉 R1 → 客户端从 R2 仍能发现全部健康节点并发请求成功（注册中心单点故障不丢服务发现）；
 * 5) 向 R2 主动下线 B → 两侧（剩余 R2）节点列表都只剩 A。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class RegistryHaDemo {
    public static void main(String[] args) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        try (ServiceRegistry r1 = new ServiceRegistry(0, 2);
             ServiceRegistry r2 = new ServiceRegistry(0, 2);
             SeckillHttpServer a = newNode();
             SeckillHttpServer b = newNode()) {
            r1.setProbeIntervalMs(100);
            r2.setProbeIntervalMs(100);
            String base1 = "http://127.0.0.1:" + r1.port();
            String base2 = "http://127.0.0.1:" + r2.port();
            r1.setPeers(base2);
            r2.setPeers(base1);
            r1.start();
            r2.start();
            a.start();
            b.start();

            // 1) 向 R1 注册 A → R2 应同步可见
            post(client, base1 + "/registry/register",
                    "{\"id\":\"A\",\"host\":\"127.0.0.1\",\"port\":" + a.port() + "}");
            waitUntil(() -> nodes(client, base2).contains("A"), 5000, "R1 注册的 A 应同步到 R2");
            System.out.println("SYNC A via R1 -> R2 ok: nodes(R2)=" + nodes(client, base2));

            // 2) 向 R2 注册 B → R1 应同步可见（且不出现环路导致重复/失败）
            post(client, base2 + "/registry/register",
                    "{\"id\":\"B\",\"host\":\"127.0.0.1\",\"port\":" + b.port() + "}");
            waitUntil(() -> nodes(client, base1).contains("B"), 5000, "R2 注册的 B 应同步到 R1");
            System.out.println("SYNC B via R2 -> R1 ok: nodes(R1)=" + nodes(client, base1));
            check(allNodes(client, base1).equals(allNodes(client, base2)),
                    "两侧全量节点视图应一致（无同步环路）: " + allNodes(client, base1) + " vs " + allNodes(client, base2));

            // 3) 关掉 R1 → 客户端从 R2 仍能发现节点并发请求成功
            r1.close();
            List<String> healthy = healthyUrls(client, base2);
            check(healthy.size() == 2, "R1 关闭后 R2 仍应有 2 个健康节点: " + healthy);
            int okCount = 0;
            for (int i = 0; i < 4; i++) {
                String target = healthy.get(i % healthy.size());
                HttpResponse<String> r = post(client, target + "/seckill/reserve",
                        "{\"userId\":\"ha-" + i + "\",\"quantity\":1}", "1");
                if (r.statusCode() == 200) okCount++;
            }
            check(okCount == 4, "R1 关闭后从 R2 发现并请求应 4/4 成功: " + okCount);
            System.out.println("HA after R1 down: healthy=" + healthy.size() + " requests ok=4/4");

            // 4) 向 R2 主动下线 B → 只剩 A
            post(client, base2 + "/registry/deregister", "{\"id\":\"B\"}");
            waitUntil(() -> nodes(client, base2).equals(List.of("A")), 3000, "下线 B 后应只剩 A");
            System.out.println("AFTER-DEREGISTER nodes(R2)=" + nodes(client, base2));
        }
        System.out.println("PASS seckill.RegistryHaDemo: peer sync both ways, R1 down still discoverable, deregister replicated");
    }

    private static SeckillHttpServer newNode() throws IOException {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 1000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static String get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body) throws Exception {
        return post(client, url, body, null);
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String activityId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (activityId != null) b.header("X-Activity-Id", activityId);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 从 /registry/nodes 提取健康节点 id 列表。 */
    private static List<String> nodes(HttpClient client, String regBase) {
        try {
            return ids(get(client, regBase + "/registry/nodes"));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String allNodes(HttpClient client, String regBase) {
        try {
            return get(client, regBase + "/registry/all");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static List<String> ids(String json) {
        List<String> list = new ArrayList<>();
        int i = 0;
        while ((i = json.indexOf("\"id\":\"", i)) >= 0) {
            int s = i + "\"id\":\"".length();
            int e = json.indexOf('"', s);
            list.add(json.substring(s, e));
            i = e;
        }
        java.util.Collections.sort(list);
        return list;
    }

    /** 从 /registry/nodes 提取健康节点 baseUrl。 */
    private static List<String> healthyUrls(HttpClient client, String regBase) {
        try {
            String body = get(client, regBase + "/registry/nodes");
            List<String> urls = new ArrayList<>();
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
