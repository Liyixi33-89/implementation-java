package seckill;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static seckill.SeckillModels.*;

/**
 * 秒杀预扣 HTTP 基准入口：
 * - 无参：快速烟雾验证（纳入统一门禁）
 * - --bench：执行两组对照实测（充足库存 vs 高竞争），打印真实指标（不预填结论数字）
 */
public final class SeckillBenchmarkRunner {
    record BenchRow(String name, int threads, int requests, int totalStock, int queuing, int soldOut,
                    int other, long elapsedMs, double reqRps, double successRps,
                    double p50Ms, double p95Ms, double p99Ms, boolean reconcileOk, String orderStatusDist) {}

    public static void main(String[] args) throws Exception {
        boolean bench = args.length > 0 && "--bench".equals(args[0]);
        Path dir = Files.createTempDirectory("seckill-bench-");
        try {
            if (!bench) {
                BenchRow row = run("smoke", 10, 20, 100, dir.resolve("smoke.wal"));
                check(row.queuing() == 20 && row.other() == 0 && row.reconcileOk(), "smoke 失败: " + row);
                System.out.println("PASS seckill.SeckillBenchmarkRunner: smoke HTTP benchmark and reconcile");
                return;
            }
            System.out.printf("ENV os=%s arch=%s java=%s cpus=%d%n",
                    System.getProperty("os.name"), System.getProperty("os.arch"),
                    System.getProperty("java.version"), Runtime.getRuntime().availableProcessors());
            // 对照 1：充足库存（无拒绝）→ 观察有效成单速率
            BenchRow r1 = run("enough-stock", 12, 300, 1000, dir.resolve("r1.wal"));
            // 对照 2：高竞争（大量拒绝）→ 观察"总请求速率"与"有效成单速率"差异
            BenchRow r2 = run("hot-contention", 12, 300, 50, dir.resolve("r2.wal"));
            for (BenchRow r : List.of(r1, r2)) {
                System.out.printf("BENCH %s threads=%d req=%d stock=%d QUEUING=%d SOLD_OUT=%d other=%d elapsedMs=%d reqRps=%.1f createdRps=%.1f p50=%.2fms p95=%.2fms p99=%.2fms reconcile=%s%n",
                        r.name(), r.threads(), r.requests(), r.totalStock(), r.queuing(), r.soldOut(), r.other(),
                        r.elapsedMs(), r.reqRps(), r.successRps(), r.p50Ms(), r.p95Ms(), r.p99Ms(), r.reconcileOk());
                System.out.println("  orderStatusDist=" + r.orderStatusDist());
            }
            System.out.println("PASS seckill.SeckillBenchmarkRunner: full HTTP benchmark completed");
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    private static BenchRow run(String name, int threads, int requests, int totalStock, Path wal) throws Exception {
        InMemoryStockStore stock = new InMemoryStockStore();
        SeckillService svc = new SeckillService(new SeckillStore(wal), stock, SeckillService.Fault.NONE);
        svc.initActivity(1L, totalStock, 0L);
        svc.initActivity(2L, 1000, 0L); // 预热专用活动，不占用压测库存

        try (SeckillHttpServer http = new SeckillHttpServer(svc, 0, Math.max(8, threads), Math.max(64, requests), 100_000)) {
            http.start();
            URI uri = URI.create("http://127.0.0.1:" + http.port() + "/seckill/reserve");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

            // 预热：独立活动，避免首次连接与 JIT 影响分位，也不占用压测库存
            for (int i = 0; i < 20; i++) {
                post(client, uri, "2", "warm-" + i);
            }

            List<Long> latencies = Collections.synchronizedList(new ArrayList<>(requests));
            java.util.concurrent.atomic.AtomicInteger queuing = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger soldOut = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger other = new java.util.concurrent.atomic.AtomicInteger();
            CountDownLatch done = new CountDownLatch(requests);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            long start = System.nanoTime();
            try {
                for (int i = 0; i < requests; i++) {
                    final int idx = i;
                    pool.submit(() -> {
                        long t0 = System.nanoTime();
                        try {
                            String body = post(client, uri, "1", "bench-" + idx);
                            if (body.contains("QUEUING")) queuing.incrementAndGet();
                            else if (body.contains("SOLD_OUT")) soldOut.incrementAndGet();
                            else other.incrementAndGet();
                        } catch (Exception e) {
                            other.incrementAndGet();
                        } finally {
                            latencies.add(System.nanoTime() - t0);
                            done.countDown();
                        }
                    });
                }
                check(done.await(60, TimeUnit.SECONDS), "基准超时");
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
            long elapsedMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            List<Long> sorted = new ArrayList<>(latencies);
            Collections.sort(sorted);

            // 对账：本活动内的逐笔核对（宽限期内不判定超时差异）
            SeckillService.ReconcileReport report = svc.reconcile(1L, System.currentTimeMillis());
            boolean reconcileOk = report.diffs() == 0;

            Activity activity = svc.store().activity(1L);
            long waitPay = svc.store().orders().stream()
                    .filter(o -> o.activityId == 1L && o.status == OrderStatus.WAIT_PAY).count();
            String dist = "activity1(waitPay=" + waitPay + ",locked=" + activity.locked + ",sold=" + activity.sold + ")";

            return new BenchRow(name, threads, requests, totalStock, queuing.get(), soldOut.get(), other.get(),
                    elapsedMs, requests * 1000.0 / elapsedMs, queuing.get() * 1000.0 / elapsedMs,
                    pct(sorted, 50), pct(sorted, 95), pct(sorted, 99), reconcileOk, dist);
        }
    }

    private static String post(HttpClient client, URI uri, String activityId, String userId) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                .header("X-Activity-Id", activityId)
                .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":\"" + userId + "\",\"quantity\":1}"))
                .build();
        HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
        return res.body();
    }

    private static double pct(List<Long> sortedNs, double p) {
        if (sortedNs.isEmpty()) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sortedNs.size()) - 1;
        idx = Math.max(0, Math.min(idx, sortedNs.size() - 1));
        return sortedNs.get(idx) / 1_000_000.0;
    }
}
