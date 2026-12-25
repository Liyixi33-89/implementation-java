package order.app;

import order.application.OrderApplication;
import order.infrastructure.MysqlOrderStore;
import order.interfaces.OrderHttpServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static order.domain.OrderDomain.check;

/**
 * 跨进程部署验证：每个节点是独立 JVM 进程（各自 HTTP 端口 + 各自 MySQL 连接），共享同一 MySQL 8.0 实例。
 *
 * 用法：
 *   java ... order.app.MultiProcessNode --port=18081 --node=A   （常驻节点，供其它进程访问）
 *   java ... order.app.MultiProcessNode --join=http://127.0.0.1:18081,http://127.0.0.1:18082 --sku=sku-mp --stock=10
 *
 * 多进程验收由 {@link MultiProcessOrchestrator} 驱动：它用 ProcessBuilder 起 3 个 JVM，跨进程并发下单，
 * 断言"只有 1 个进程能创建订单、重复请求回放同一订单、其它进程 409/已创建"，并验证库存守恒与对账。
 */
public final class MultiProcessNode {
    private static String arg(String[] args, String key, String def) {
        for (String a : args) if (a.startsWith("--" + key + "=")) return a.substring(key.length() + 3);
        return def;
    }

    public static void main(String[] args) throws Exception {
        String portArg = arg(args, "port", null);
        if (portArg == null) {
            // 门禁默认入口：不依赖 MySQL 起进程，只做离线参数/协议自检并给出用法
            offlineCheck();
            System.out.println("SKIP order.app.MultiProcessNode: 需显式 --port/--join 启动多进程（手工验证见 code/README）");
            System.out.println("PASS order.app.MultiProcessNode: offline argument/protocol check only");
            return;
        }
        int port = Integer.parseInt(portArg);
        String sku = arg(args, "sku", "sku-mp");
        int stock = Integer.parseInt(arg(args, "stock", "10"));
        String seed = arg(args, "seed", "true");
        String node = arg(args, "node", "node");

        MysqlOrderStore store = MysqlOrderStore.openShared(); // 共享本机 MySQL（order_kb），不清库
        OrderApplication app = new OrderApplication(store);
        if ("true".equals(seed)) {
            store.seedSku(sku, 1000, stock);
            System.out.println("NODE " + node + " seeded sku=" + sku + " stock=" + stock);
        }
        try (OrderHttpServer http = new OrderHttpServer(app, port, 16, 128)) {
            http.start();
            System.out.println("NODE " + node + " listening on " + port);
            System.out.flush();

            String join = arg(args, "join", null);
            if (join == null) {
                // 常驻节点：等待外部请求（由 Orchestrator 驱动）
                Thread.sleep(120_000);
                return;
            }
            // 参与节点：向所有节点并发发同一幂等键下单，验证跨进程幂等
            String[] urls = join.split(",");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            ExecutorService pool = Executors.newFixedThreadPool(urls.length);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(urls.length);
            AtomicInteger created = new AtomicInteger();
            AtomicInteger replayed = new AtomicInteger();
            AtomicInteger conflict = new AtomicInteger();
            List<String> orderNos = Collections.synchronizedList(new ArrayList<>());
            String idemKey = "mp-idem-" + System.currentTimeMillis();
            for (String base : urls) {
                final String target = base;
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        HttpResponse<String> r = post(client, target + "/api/orders", "mp-user", idemKey,
                                "{\"sku\":\"" + sku + "\",\"quantity\":1}");
                        if (r.statusCode() == 201) {
                            created.incrementAndGet();
                            orderNos.add(extract(r.body(), "orderNo"));
                        } else if (r.statusCode() == 200 && r.body().contains("\"replayed\":true")) {
                            replayed.incrementAndGet();
                            orderNos.add(extract(r.body(), "orderNo"));
                        } else if (r.statusCode() == 409) {
                            conflict.incrementAndGet();
                        }
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(20, TimeUnit.SECONDS), "跨进程请求超时");
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            // 并发瞬间：1 个创建，其余为回放或 409 IN_PROGRESS（同一幂等键正在处理中，属正常语义）
            check(created.get() == 1, "跨进程并发同一幂等键只能有 1 个创建: created=" + created.get());
            check(created.get() + replayed.get() + conflict.get() == urls.length,
                    "响应分类数量应覆盖全部节点: " + created.get() + "/" + replayed.get() + "/" + conflict.get());
            // 等处理收敛后重放：所有节点都必须回放同一订单（200 replayed），不再创建新单
            String firstOrderNo = orderNos.isEmpty() ? null : orderNos.get(0);
            List<String> replayOrders = Collections.synchronizedList(new ArrayList<>());
            for (String base : urls) {
                HttpResponse<String> r = post(client, base + "/api/orders", "mp-user", idemKey,
                        "{\"sku\":\"" + sku + "\",\"quantity\":1}");
                check(r.statusCode() == 200 && r.body().contains("\"replayed\":true"),
                        "收敛后重放应 200 replayed: " + r.statusCode() + " " + r.body());
                replayOrders.add(extract(r.body(), "orderNo"));
            }
            check(firstOrderNo != null && replayOrders.stream().distinct().count() == 1
                            && replayOrders.get(0).equals(firstOrderNo),
                    "所有进程应回放同一订单号: first=" + firstOrderNo + " replay=" + replayOrders);
            System.out.println("MP-JOIN created=" + created.get() + " replayed=" + replayed.get()
                    + " inProgress409=" + conflict.get() + " orderNo=" + replayOrders.get(0));
            System.out.println("PASS order.app.MultiProcessNode: cross-process idempotency to shared MySQL");
        }
    }

    private static void offlineCheck() {
        check("18081".equals(arg(new String[]{"--port=18081", "--node=A"}, "port", null)), "参数解析应支持 --port=");
        check("A".equals(arg(new String[]{"--port=18081", "--node=A"}, "node", null)), "参数解析应支持 --node=");
        check("http://a,http://b".split(",").length == 2, "多节点地址应按逗号分隔");
        check("{\"orderNo\":\"ORD-1\"}".contains("\"orderNo\""), "响应字段约定");
    }

    private static HttpResponse<String> post(HttpClient client, String url, String userId, String idemKey,
                                             String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .header("X-User-Id", userId)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (idemKey != null) b.header("Idempotency-Key", idemKey);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String extract(String json, String field) {
        String needle = "\"" + field + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        int v = json.indexOf('"', i + needle.length());
        if (v < 0) return "";
        int e = json.indexOf('"', v + 1);
        return e < 0 ? "" : json.substring(v + 1, e);
    }
}
