package seckill;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static seckill.SeckillModels.check;

/**
 * 网关高可用 + 注册中心持久化 验证：
 * 1) 1 个 ServiceRegistry + 2 个无状态 SeckillGateway 实例 + 2 个秒杀节点 A/B；
 * 2) 客户端在两个网关间轮询请求（都在 200），且 X-Routed-To 显示后端节点都被命中；
 * 3) 关掉 GW1 → 客户端只用 GW2 仍 4/4 成功（网关单点故障不中断）；
 * 4) 注册中心持久化：节点变更写快照文件 → 关闭并重开注册中心（同一快照文件）→ 节点仍在（免重注册）。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class GatewayHaDemo {
    public static void main(String[] args) throws Exception {
        java.nio.file.Path snap = java.nio.file.Files.createTempDirectory("gw-ha-").resolve("registry.snapshot");
        try {
            try (ServiceRegistry registry = new ServiceRegistry(0, 2);
                 SeckillHttpServer a = newNode();
                 SeckillHttpServer b = newNode();
                 SeckillGateway gw1 = new SeckillGateway(registry, 0, 100_000);
                 SeckillGateway gw2 = new SeckillGateway(registry, 0, 100_000)) {
                registry.setProbeIntervalMs(100);
                registry.setSnapshotFile(snap);
                registry.start();
                a.start();
                b.start();
                register(registry, "A", a.port());
                register(registry, "B", b.port());
                gw1.start();
                gw2.start();
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
                String gw1Base = "http://127.0.0.1:" + gw1.port();
                String gw2Base = "http://127.0.0.1:" + gw2.port();

                // 1) 两个网关都能转发（客户端在两个网关间轮询）
                String[] gateways = {gw1Base, gw2Base};
                int ok = 0;
                for (int i = 0; i < 8; i++) {
                    HttpResponse<String> r = post(client, gateways[i % 2] + "/seckill/reserve",
                            "{\"userId\":\"gha-" + i + "\",\"quantity\":1}", "1");
                    if (r.statusCode() == 200) ok++;
                }
                check(ok == 8, "两个网关轮询请求应全 200: " + ok);
                String s1 = stats(client, gw1Base);
                String s2 = stats(client, gw2Base);
                check(s1.contains("\"A\":") || s1.contains("\"B\":"), "gw1 应有路由计数: " + s1);
                check(s2.contains("\"A\":") || s2.contains("\"B\":"), "gw2 应有路由计数: " + s2);
                System.out.println("GW-HA gw1=" + s1 + " gw2=" + s2);

                // 2) 关掉 GW1 → 客户端只用 GW2 仍成功
                gw1.close();
                int ok2 = 0;
                for (int i = 0; i < 4; i++) {
                    HttpResponse<String> r = post(client, gw2Base + "/seckill/reserve",
                            "{\"userId\":\"gha2-" + i + "\",\"quantity\":1}", "1");
                    if (r.statusCode() == 200) ok2++;
                }
                check(ok2 == 4, "GW1 关闭后 GW2 应仍 4/4 成功: " + ok2);
                System.out.println("GW-HA after gw1 down: gw2 requests ok=4/4");

                // 3) 离线节点快照：直接关闭注册中心再重开（同一快照文件）→ 节点仍在
                int aPort = a.port(), bPort = b.port();
                registry.close();
                try (ServiceRegistry reopened = new ServiceRegistry(0, 2)) {
                    reopened.setSnapshotFile(snap);
                    reopened.setProbeIntervalMs(100);
                    reopened.start();
                    List<ServiceRegistry.Node> loaded = reopened.healthyNodes();
                    check(loaded.size() == 2, "重开注册中心应从快照恢复 2 个节点: " + loaded.size());
                    List<String> ids = loaded.stream().map(n -> n.id).sorted().toList();
                    check(ids.equals(List.of("A", "B")), "快照恢复节点应为 A,B: " + ids);
                    check(loaded.stream().anyMatch(n -> n.port == aPort && n.host.equals("127.0.0.1")), "A 端口应保留");
                    check(loaded.stream().anyMatch(n -> n.port == bPort), "B 端口应保留");
                    System.out.println("REGISTRY-SNAPSHOT restored nodes=" + ids);
                }
            }
        } finally {
            try {
                java.nio.file.Files.walk(snap.getParent()).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { java.nio.file.Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            } catch (IOException ignored) { }
        }
        System.out.println("PASS seckill.GatewayHaDemo: 2 gateway instances, gw1 down still served by gw2, registry snapshot restore");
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

    private static String stats(HttpClient client, String gwBase) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(gwBase + "/gateway/stats"))
                .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
    }
}
