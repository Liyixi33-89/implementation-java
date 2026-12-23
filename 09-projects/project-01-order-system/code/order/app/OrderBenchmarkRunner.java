package order.app;

import order.application.OrderApplication;
import order.infrastructure.WalOrderStore;
import order.interfaces.OrderHttpServer;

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
import java.util.concurrent.atomic.AtomicInteger;

import static order.domain.OrderDomain.check;

/**
 * 项目一本地 HTTP 基准压测与对账校验入口：
 * - 无参运行：快速验证（用于 CI / run_examples.py）；
 * - 传 --bench：执行真实 HTTP 预热 + 两轮对比实测，输出可复现指标，不伪造数字。
 */
public final class OrderBenchmarkRunner {
    record BenchResult(String name, int threads, int totalRequests, int created201, int replayed200,
                       int conflict409, int outOfStock422, int otherStatus, long elapsedMs, double rps,
                       double successRps, double p50Ms, double p95Ms, double p99Ms, boolean reconcileOk) {}

    static BenchResult runRound(String name, int totalStock, int requests, int threads,
                                boolean contendSameUserReplay, Path walPath) throws Exception {
        WalOrderStore store = new WalOrderStore(walPath);
        store.seedSku("bench-sku", 1990, totalStock);
        OrderApplication app = new OrderApplication(store);

        try (OrderHttpServer http = new OrderHttpServer(app, 0, Math.max(8, threads), Math.max(64, requests))) {
            http.start();
            URI ordersUri = URI.create("http://127.0.0.1:" + http.port() + "/api/orders");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

            // 预热：避免 JIT 首次编译污染延迟分布（独立 SKU，不污染压测 SKU）
            store.seedSku("warmup-sku", 100, 100);
            for (int w = 0; w < 20; w++) {
                HttpRequest req = HttpRequest.newBuilder(ordersUri)
                        .timeout(Duration.ofSeconds(3))
                        .header("X-User-Id", "warm-" + w)
                        .header("Idempotency-Key", "warm-k-" + w)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"sku\":\"warmup-sku\",\"quantity\":1}"))
                        .build();
                HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
                check(res.statusCode() == 201, "预热请求失败: " + res.statusCode());
            }

            List<Long> latenciesNs = Collections.synchronizedList(new ArrayList<>(requests));
            AtomicInteger c201 = new AtomicInteger();
            AtomicInteger c200 = new AtomicInteger();
            AtomicInteger c409 = new AtomicInteger();
            AtomicInteger c422 = new AtomicInteger();
            AtomicInteger cOther = new AtomicInteger();
            CountDownLatch done = new CountDownLatch(requests);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            long startNs = System.nanoTime();
            try {
                for (int i = 0; i < requests; i++) {
                    final int idx = i;
                    pool.submit(() -> {
                        long t0 = System.nanoTime();
                        try {
                            String uid = contendSameUserReplay ? "user-" + (idx % 20) : "user-" + idx;
                            String idem = contendSameUserReplay ? "idem-" + (idx % 40) : "idem-" + idx;
                            HttpRequest req = HttpRequest.newBuilder(ordersUri)
                                    .timeout(Duration.ofSeconds(3))
                                    .header("X-User-Id", uid)
                                    .header("Idempotency-Key", idem)
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"sku\":\"bench-sku\",\"quantity\":1}"))
                                    .build();
                            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
                            switch (res.statusCode()) {
                                case 201 -> c201.incrementAndGet();
                                case 200 -> c200.incrementAndGet();
                                case 409 -> c409.incrementAndGet();
                                case 422 -> c422.incrementAndGet();
                                default -> cOther.incrementAndGet();
                            }
                        } catch (Exception e) {
                            cOther.incrementAndGet();
                        } finally {
                            latenciesNs.add(System.nanoTime() - t0);
                            done.countDown();
                        }
                    });
                }
                check(done.await(30, TimeUnit.SECONDS), "基准压测超时");
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
            long elapsedMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs));
            List<Long> sorted = new ArrayList<>(latenciesNs);
            Collections.sort(sorted);

            double p50 = percentileMs(sorted, 50);
            double p95 = percentileMs(sorted, 95);
            double p99 = percentileMs(sorted, 99);
            double rps = requests * 1000.0 / elapsedMs;
            double successRps = c201.get() * 1000.0 / elapsedMs;
            boolean ok = app.reconcile().isEmpty();
            check(ok, "压测后对账失败: " + app.reconcile());
            return new BenchResult(name, threads, requests, c201.get(), c200.get(), c409.get(), c422.get(), cOther.get(),
                    elapsedMs, rps, successRps, p50, p95, p99, ok);
        }
    }

    private static double percentileMs(List<Long> sortedNs, double p) {
        if (sortedNs.isEmpty()) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sortedNs.size()) - 1;
        idx = Math.max(0, Math.min(idx, sortedNs.size() - 1));
        return sortedNs.get(idx) / 1_000_000.0;
    }

    public static void main(String[] args) throws Exception {
        boolean fullBench = args.length > 0 && "--bench".equals(args[0]);
        Path tempDir = Files.createTempDirectory("order-bench-");
        try {
            if (!fullBench) {
                BenchResult smoke = runRound("smoke", 50, 40, 4, false, tempDir.resolve("smoke.wal"));
                check(smoke.created201() == 40 && smoke.otherStatus() == 0 && smoke.reconcileOk(),
                        "smoke 验证异常: " + smoke);
                System.out.println("PASS order.app.OrderBenchmarkRunner: smoke HTTP benchmark and reconcile");
                return;
            }
            System.out.printf("ENV os=%s arch=%s java=%s cpus=%d%n",
                    System.getProperty("os.name"), System.getProperty("os.arch"),
                    System.getProperty("java.version"), Runtime.getRuntime().availableProcessors());
            BenchResult r1 = runRound("enough-stock-no-replay", 500, 300, 8, false, tempDir.resolve("r1.wal"));
            BenchResult r2 = runRound("hot-contention-and-replay", 100, 300, 12, false, tempDir.resolve("r2.wal"));
            BenchResult r3 = runRound("idempotent-replay-mix", 100, 300, 12, true, tempDir.resolve("r3.wal"));
            for (BenchResult r : List.of(r1, r2, r3)) {
                System.out.printf("BENCH %s threads=%d req=%d 201=%d 200=%d 409=%d 422=%d other=%d elapsedMs=%d reqRps=%.1f createdRps=%.1f p50=%.2fms p95=%.2fms p99=%.2fms reconcile=%s%n",
                        r.name(), r.threads(), r.totalRequests(), r.created201(), r.replayed200(), r.conflict409(), r.outOfStock422(),
                        r.otherStatus(), r.elapsedMs(), r.rps(), r.successRps(), r.p50Ms(), r.p95Ms(), r.p99Ms(), r.reconcileOk());
            }
            System.out.println("PASS order.app.OrderBenchmarkRunner: full local HTTP benchmark completed");
        } finally {
            Files.walk(tempDir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
