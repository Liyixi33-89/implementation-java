package seckill;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static seckill.SeckillModels.check;

/**
 * 注册中心变更推送（SSE，替代轮询 /registry/nodes）验证：
 * 1) 客户端打开 GET /registry/watch 长连接 → 首帧收到 SNAPSHOT；
 * 2) 注册 A/B → 客户端收到 REGISTER 事件（含最新健康节点列表）；
 * 3) 杀掉 A → 健康检查失败摘除 → 客户端收到 HEALTH 事件（A 不再在 nodes 中）；
 * 4) 下线 B → 客户端收到 DEREGISTER；
 * 5) 全程客户端没有轮询 /registry/nodes：事件由服务端主动推送。
 *
 * 进程内运行（JDK HttpServer），门禁默认直接执行。
 */
public final class RegistryWatchDemo {
    public static void main(String[] args) throws Exception {
        try (ServiceRegistry registry = new ServiceRegistry(0, 2);
             SeckillHttpServer a = newNode();
             SeckillHttpServer b = newNode()) {
            registry.setProbeIntervalMs(100);
            registry.start();
            a.start();
            b.start();
            String base = "http://127.0.0.1:" + registry.port();

            List<String> events = new CopyOnWriteArrayList<>();
            CountDownLatch subscribed = new CountDownLatch(1);
            Thread watcher = new Thread(() -> {
                try {
                    HttpURLConnection conn = (HttpURLConnection) new URL(base + "/registry/watch").openConnection();
                    conn.setReadTimeout(35_000);
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (line.startsWith("data: ")) {
                                events.add(line.substring(6));
                                subscribed.countDown();
                            }
                        }
                    }
                } catch (IOException ignored) { }
            });
            watcher.setDaemon(true);
            watcher.start();

            // 1) 首帧 SNAPSHOT
            check(subscribed.await(5, TimeUnit.SECONDS), "订阅应收到 SNAPSHOT: " + events);
            check(events.get(0).contains("SNAPSHOT"), "首帧应为 SNAPSHOT: " + events.get(0));
            System.out.println("WATCH snapshot received");

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            // 2) 注册 A/B → 推送 REGISTER
            post(client, base + "/registry/register", "{\"id\":\"A\",\"host\":\"127.0.0.1\",\"port\":" + a.port() + "}");
            post(client, base + "/registry/register", "{\"id\":\"B\",\"host\":\"127.0.0.1\",\"port\":" + b.port() + "}");
            waitUntil(() -> events.stream().filter(e -> e.contains("REGISTER")).count() >= 2, 5000, "应推送 2 个 REGISTER");
            check(events.stream().anyMatch(e -> e.contains("REGISTER") && e.contains("\"A\"")), "REGISTER 事件应含 A");
            System.out.println("WATCH register events=" + events.stream().filter(e -> e.contains("REGISTER")).count());

            // 3) 杀 A → 健康摘除 → 推送 HEALTH
            a.close();
            waitUntil(() -> events.stream().anyMatch(e -> e.contains("HEALTH") && e.contains("\"A\"")), 8000,
                    "A 被摘除时应推送 HEALTH 事件");
            String healthEv = events.stream().filter(e -> e.contains("HEALTH")).findFirst().orElse("");
            int nodesStart = healthEv.indexOf("\"nodes\":");
            check(nodesStart >= 0 && !healthEv.substring(nodesStart).contains("\"id\":\"A\""),
                    "HEALTH 事件的健康节点列表不应再含 A: " + healthEv);
            System.out.println("WATCH health event received");

            // 4) 下线 B → 推送 DEREGISTER
            post(client, base + "/registry/deregister", "{\"id\":\"B\"}");
            waitUntil(() -> events.stream().anyMatch(e -> e.contains("DEREGISTER") && e.contains("\"B\"")), 5000,
                    "B 下线应推送 DEREGISTER");
            System.out.println("WATCH deregister event received");
        }
        System.out.println("PASS seckill.RegistryWatchDemo: SSE push snapshot/register/health/deregister without polling");
    }

    private static SeckillHttpServer newNode() throws IOException {
        SeckillService svc = new SeckillService(new SeckillStore(null), new InMemoryStockStore(), SeckillService.Fault.NONE);
        svc.initActivity(1L, 1000, 0L);
        return new SeckillHttpServer(svc, 0, 16, 256, 100_000);
    }

    private static void post(HttpClient client, String url, String body) throws Exception {
        client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.discarding());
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
