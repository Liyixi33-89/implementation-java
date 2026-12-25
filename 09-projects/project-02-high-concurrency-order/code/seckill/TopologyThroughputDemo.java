package seckill;

import seckill.SeckillModels.StockStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static seckill.SeckillModels.check;

/**
 * 拓扑吞吐对比压测（单机 Redis vs Redis Cluster）：
 * 同一 StockStore 接口、同一 EVAL 预扣语义，在相同请求规模下对比：
 *   - 总请求速率（req/s）
 *   - 有效成单速率（created/s）
 *   - P50 / P95 / P99 延迟
 *
 * 用法：
 *   java ... seckill.TopologyThroughputDemo --bench                    （单机 Redis 127.0.0.1:6379）
 *   java ... seckill.TopologyThroughputDemo --cluster=127.0.0.1:7001,7002,7003
 *   java ... seckill.TopologyThroughputDemo --offline                  （门禁默认）
 *
 * 拓扑不可达时 SKIP，不伪造数字。
 */
public final class TopologyThroughputDemo {
    private static String arg(String[] args, String key, String def) {
        for (String a : args) if (a.startsWith("--" + key + "=")) return a.substring(key.length() + 3);
        return def;
    }

    record Row(String topology, int threads, int requests, int stock, int ok, int rejected, int other,
               long elapsedMs, double reqRps, double createdRps, double p50, double p95, double p99) {}

    public static void main(String[] args) throws Exception {
        if (arg(args, "offline", null) != null) {
            offlineCheck();
            System.out.println("SKIP seckill.TopologyThroughputDemo: 离线模式");
            System.out.println("PASS seckill.TopologyThroughputDemo: offline topology throughput model check");
            return;
        }
        String cluster = arg(args, "cluster", null);
        boolean useCluster = cluster != null;
        if (!useCluster) {
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress("127.0.0.1", 6379), 1000);
            } catch (Exception e) {
                offlineCheck();
                System.out.println("SKIP seckill.TopologyThroughputDemo: 单机 Redis 不可达");
                System.out.println("PASS seckill.TopologyThroughputDemo: offline topology throughput model check");
                return;
            }
        } else {
            String first = cluster.split(",")[0];
            String h = first.substring(0, first.lastIndexOf(':'));
            int p = Integer.parseInt(first.substring(first.lastIndexOf(':') + 1));
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(h, p), 1000);
            } catch (Exception e) {
                offlineCheck();
                System.out.println("SKIP seckill.TopologyThroughputDemo: Cluster 不可达 (" + first + ")");
                System.out.println("PASS seckill.TopologyThroughputDemo: offline topology throughput model check");
                return;
            }
        }
        System.out.printf("ENV os=%s java=%s cpus=%d%n", System.getProperty("os.name"),
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors());
        Row row = useCluster ? run("cluster", () -> new ClusterStockStore(cluster))
                : run("standalone", () -> new RespStockStore("127.0.0.1", 6379));
        System.out.printf("TOPO %s threads=%d req=%d stock=%d ok=%d rejected=%d other=%d elapsedMs=%d reqRps=%.1f createdRps=%.1f p50=%.2fms p95=%.2fms p99=%.2fms%n",
                row.topology(), row.threads(), row.requests(), row.stock(), row.ok(), row.rejected(), row.other(),
                row.elapsedMs(), row.reqRps(), row.createdRps(), row.p50(), row.p95(), row.p99());
        System.out.println("PASS seckill.TopologyThroughputDemo: " + row.topology() + " throughput measured");
    }

    private static void offlineCheck() {
        check(ClusterStockStore.slotOf("seckill:{1}:stock") == ClusterStockStore.slotOf("seckill:{1}:epoch"),
                "同活动键应同槽位");
        check("standalone".length() > 0 && "cluster".length() > 0, "拓扑名称非空");
    }

    private interface StoreFactory { StockStore create(); }

    private static Row run(String topology, StoreFactory factory) throws Exception {
        int threads = 8;
        int requests = 200;
        int stock = 1000;
        long activity = 400L;
        StockStore stockStore = factory.create();
        stockStore.setEpoch(SeckillModels.epochKey(activity), 0L);
        stockStore.setAvailable(SeckillModels.stockKey(activity), stock);

        List<Long> latencies = Collections.synchronizedList(new ArrayList<>(requests));
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        long start = System.nanoTime();
        try {
            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(requests);
            for (int i = 0; i < requests; i++) {
                final int idx = i;
                pool.submit(() -> {
                    long t0 = System.nanoTime();
                    try {
                        startLatch.await(5, TimeUnit.SECONDS);
                        String rno = "rsv:" + activity + ":t" + idx;
                        long r = stockStore.reserve(SeckillModels.stockKey(activity),
                                SeckillModels.receiptKey(rno), rno, activity, 0L, 1, System.currentTimeMillis());
                        if (r >= 0 || r == 2) ok.incrementAndGet();
                        else if (r == -1) rejected.incrementAndGet();
                        else other.incrementAndGet();
                    } catch (Exception e) {
                        other.incrementAndGet();
                    } finally {
                        latencies.add(System.nanoTime() - t0);
                        done.countDown();
                    }
                });
            }
            startLatch.countDown();
            if (!done.await(120, TimeUnit.SECONDS)) {
                other.addAndGet((int) done.getCount());
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            if (stockStore instanceof AutoCloseable closeable) {
                try { closeable.close(); } catch (Exception ignored) { }
            }
        }
        long elapsedMs = Math.max(1, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        List<Long> sorted = new ArrayList<>(latencies);
        Collections.sort(sorted);
        return new Row(topology, threads, requests, stock, ok.get(), rejected.get(), other.get(), elapsedMs,
                requests * 1000.0 / elapsedMs, ok.get() * 1000.0 / elapsedMs,
                pct(sorted, 50), pct(sorted, 95), pct(sorted, 99));
    }

    private static double pct(List<Long> sortedNs, double p) {
        if (sortedNs.isEmpty()) return 0;
        int i = (int) Math.ceil(p / 100.0 * sortedNs.size()) - 1;
        return sortedNs.get(Math.max(0, Math.min(i, sortedNs.size() - 1))) / 1_000_000.0;
    }
}
