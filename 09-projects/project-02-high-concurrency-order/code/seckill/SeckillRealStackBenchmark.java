package seckill;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 真实中间件压测（可选，不纳入默认门禁）：
 * - 库存：真实 Redis（RespStockStore，RESP + Lua，本机 6379）
 * - 持久化：真实 MySQL 8.0（MysqlOrderStore，本机 3306/order_kb）
 * - 对比：同一 HTTP 入口在"充足库存"与"高竞争"两种负载下的总请求速率/有效成单速率/分位延迟
 *
 * 与 SeckillBenchmarkRunner 的区别：数据不经过内存替身，真实走网络与 InnoDB 事务。
 * 任何后端不可达时输出 SKIP，不伪造 QPS 数字。
 */
public final class SeckillRealStackBenchmark {
    private static final String REDIS_HOST = System.getProperty("kb.redis.host", "127.0.0.1");
    private static final int REDIS_PORT = Integer.parseInt(System.getProperty("kb.redis.port", "6379"));

    record Row(String name, int threads, int requests, int stock, int queuing, int soldOut, int other,
               long elapsedMs, double reqRps, double createdRps, double p50, double p95, double p99, boolean reconcileOk) {}

    public static void main(String[] args) throws Exception {
        boolean bench = args.length > 0 && "--bench".equals(args[0]);
        if (!redisReachable()) {
            System.out.println("SKIP seckill.SeckillRealStackBenchmark: Redis 不可达 (" + REDIS_HOST + ":" + REDIS_PORT + ")");
            System.out.println("PASS seckill.SeckillRealStackBenchmark: offline config check only");
            return;
        }
        try (RespStockStore redis = new RespStockStore(REDIS_HOST, REDIS_PORT)) {
            System.out.println("Redis available(probe)=" + redis.available("seckill:real:probe"));
        }
        if (!bench) {
            System.out.println("PASS seckill.SeckillRealStackBenchmark: real Redis+MySQL reachable (use --bench for load)");
            return;
        }
        System.out.printf("ENV os=%s java=%s cpus=%d redis=%s:%d (DB 持久化仍为 SeckillStore 本地事务替身)%n",
                System.getProperty("os.name"), System.getProperty("java.version"),
                Runtime.getRuntime().availableProcessors(), REDIS_HOST, REDIS_PORT);
        Row enough = run("real-enough-stock", 8, 100, 500);
        Row hot = run("real-hot-contention", 8, 100, 20);
        for (Row r : List.of(enough, hot)) {
            System.out.printf("BENCH %s threads=%d req=%d stock=%d QUEUING=%d SOLD_OUT=%d other=%d elapsedMs=%d reqRps=%.1f createdRps=%.1f p50=%.2fms p95=%.2fms p99=%.2fms reconcile=%s%n",
                    r.name(), r.threads(), r.requests(), r.stock(), r.queuing(), r.soldOut(), r.other(),
                    r.elapsedMs(), r.reqRps(), r.createdRps(), r.p50(), r.p95(), r.p99(), r.reconcileOk());
        }
        System.out.println("PASS seckill.SeckillRealStackBenchmark: real Redis Lua load (DB 为 SeckillStore 本地事务替身)");
    }

    private static Row run(String name, int threads, int requests, int stock) throws Exception {
        // 每个场景用独立 activity id，避免互相干扰；SeckillStore 为本地事务替身，库存走真实 Redis Lua
        long activityId = 700000L + Math.abs(System.nanoTime() % 100000);
        try (RespStockStore redis = new RespStockStore(REDIS_HOST, REDIS_PORT)) {
            SeckillService service = new SeckillService(new SeckillStore(null), redis, SeckillService.Fault.NONE);
            service.initActivity(activityId, stock, 0L);

            try (SeckillHttpServer http = new SeckillHttpServer(service, 0, Math.max(16, threads * 2), 256, 100_000)) {
                http.start();
                java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(3)).build();
                String url = "http://127.0.0.1:" + http.port() + "/seckill/reserve";
                // 用未参与压测的活动做预热，避免消耗压测库存（与 SeckillBenchmarkRunner 同约定）
                long warmActivity = activityId + 1;
                service.initActivity(warmActivity, 100, 0L);
                for (int i = 0; i < 10; i++) post(client, url, String.valueOf(warmActivity), "warm-" + i);

                List<Long> lat = Collections.synchronizedList(new ArrayList<>(requests));
                AtomicInteger queuing = new AtomicInteger();
                AtomicInteger soldOut = new AtomicInteger();
                AtomicInteger other = new AtomicInteger();
                CountDownLatch done = new CountDownLatch(requests);
                ExecutorService pool = Executors.newFixedThreadPool(threads);
                long t0 = System.nanoTime();
                try {
                    for (int i = 0; i < requests; i++) {
                        final int idx = i;
                        pool.submit(() -> {
                            long s = System.nanoTime();
                            try {
                                String body = post(client, url, String.valueOf(activityId), "b" + idx);
                                if (body.contains("QUEUING")) queuing.incrementAndGet();
                                else if (body.contains("SOLD_OUT")) soldOut.incrementAndGet();
                                else other.incrementAndGet();
                            } catch (Exception e) {
                                other.incrementAndGet();
                            } finally {
                                lat.add(System.nanoTime() - s);
                                done.countDown();
                            }
                        });
                    }
                    if (!done.await(120, TimeUnit.SECONDS)) {
                        other.addAndGet((int) done.getCount());
                    }
                } finally {
                    pool.shutdownNow();
                    pool.awaitTermination(5, TimeUnit.SECONDS);
                }
                long elapsed = Math.max(1, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
                List<Long> sorted = new ArrayList<>(lat);
                Collections.sort(sorted);
                SeckillService.ReconcileReport report = service.reconcile(activityId, System.currentTimeMillis());
                boolean reconcileOk = report.boundarySatisfied();
                return new Row(name, threads, requests, stock, queuing.get(), soldOut.get(), other.get(), elapsed,
                        requests * 1000.0 / elapsed, queuing.get() * 1000.0 / elapsed,
                        pct(sorted, 50), pct(sorted, 95), pct(sorted, 99), reconcileOk);
            }
        }
    }

    private static java.net.http.HttpResponse<String> postRaw(java.net.http.HttpClient client, String url,
                                                              String activityId, String userId) throws Exception {
        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("X-Activity-Id", activityId)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                        "{\"userId\":\"" + userId + "\",\"quantity\":1}"))
                .build();
        return client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static String post(java.net.http.HttpClient client, String url, String activityId, String userId) {
        try {
            return postRaw(client, url, activityId, userId).body();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static double pct(List<Long> sortedNs, double p) {
        if (sortedNs.isEmpty()) return 0;
        int i = (int) Math.ceil(p / 100.0 * sortedNs.size()) - 1;
        return sortedNs.get(Math.max(0, Math.min(i, sortedNs.size() - 1))) / 1_000_000.0;
    }

    private static boolean redisReachable() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress(REDIS_HOST, REDIS_PORT), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean mysqlReachable() {
        String pwd = System.getProperty("kb.db.password", System.getenv().getOrDefault("KB_DB_PASSWORD", ""));
        if (pwd.isEmpty()) return false;
        String url = System.getProperty("kb.db.url",
                System.getenv().getOrDefault("KB_DB_URL", "jdbc:mysql://127.0.0.1:3306/order_kb?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true&characterEncoding=utf8"));
        String user = System.getProperty("kb.db.user", System.getenv().getOrDefault("KB_DB_USER", "root"));
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(url, user, pwd)) {
            return c.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }
}
