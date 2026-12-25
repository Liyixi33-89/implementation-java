package seckill;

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

import static seckill.SeckillModels.*;

/**
 * 项目二跨进程部署验证：3 个独立 JVM 各自跑 HTTP 端点，共享同一 MySQL(sk) 与同一 Redis。
 *
 * 用法：
 *   java ... seckill.SeckillMultiProcessNode --port=18091 --node=P1 --activity=300 --stock=15 --seed=true
 *   java ... seckill.SeckillMultiProcessNode --port=18092 --node=P2 --activity=300 --seed=false
 *   java ... seckill.SeckillMultiProcessNode --port=18093 --node=P3 --activity=300 --seed=false
 *   java ... seckill.SeckillMultiProcessNode --port=0 --join=http://127.0.0.1:18091,...,18093 --activity=300 --stock=15
 *
 * 验证点：
 * 1) 30 个不同用户并发跨 3 个节点抢 15 件 → 恰好 15 QUEUING、15 SOLD_OUT，无 500/409；
 * 2) 同一用户在 3 个节点并发 → 只产生 1 条预扣（唯一键 activity_id+user_id），所有响应均为成功语义；
 * 3) 共享 MySQL 中 activity 库存守恒，对账 0 差异。
 */
public final class SeckillMultiProcessNode {
    private static String arg(String[] args, String key, String def) {
        for (String a : args) if (a.startsWith("--" + key + "=")) return a.substring(key.length() + 3);
        return def;
    }

    public static void main(String[] args) throws Exception {
        String portArg = arg(args, "port", null);
        if (portArg == null) {
            offlineCheck();
            System.out.println("SKIP seckill.SeckillMultiProcessNode: 需显式 --port/--join 启动多进程（见 code/README）");
            System.out.println("PASS seckill.SeckillMultiProcessNode: offline argument/protocol check only");
            return;
        }
        int port = Integer.parseInt(portArg);
        long activity = Long.parseLong(arg(args, "activity", "300"));
        int stock = Integer.parseInt(arg(args, "stock", "15"));
        boolean seed = "true".equals(arg(args, "seed", "false"));
        String node = arg(args, "node", "node");

        MysqlSeckillStore store = new MysqlSeckillStore();
        if (seed) {
            store.resetData();          // 仅节点 1 清库并初始化活动
        }
        StockStore redis = new RespStockStore("127.0.0.1", 6379);
        SeckillService svc = new SeckillService(store, redis, SeckillService.Fault.NONE);
        if (seed) {
            svc.initActivity(activity, stock, 0L);
            System.out.println("NODE " + node + " seeded activity=" + activity + " stock=" + stock);
        }
        try (SeckillHttpServer http = new SeckillHttpServer(svc, port, 16, 256, 100_000)) {
            http.start();
            System.out.println("NODE " + node + " listening on " + port);
            System.out.flush();

            String join = arg(args, "join", null);
            if (join == null) {
                Thread.sleep(120_000);
                return;
            }
            verify(join, activity, stock);
        }
    }

    private static void offlineCheck() {
        check("18091".equals(arg(new String[]{"--port=18091"}, "port", null)), "参数解析应支持 --port=");
        check("300".equals(arg(new String[]{"--activity=300"}, "activity", "300")), "参数解析应支持 --activity=");
        check(URI.create("http://127.0.0.1:18091/seckill/reserve").getPath().equals("/seckill/reserve"), "端点路径约定");
    }

    private static void verify(String join, long activity, int stock) throws Exception {
        String[] bases = join.split(",");
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        // ---------- 1) 30 个不同用户并发跨 3 节点抢 stock 件 ----------
        int users = stock * 2;
        int threadsPerNode = (users + bases.length - 1) / bases.length;
        ExecutorService pool = Executors.newFixedThreadPool(users);
        AtomicInteger queuing = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        try {
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(users);
            for (int i = 0; i < users; i++) {
                final int idx = i;
                final String base = bases[idx % bases.length];
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        HttpResponse<String> r = post(client, base + "/seckill/reserve", activity,
                                "{\"userId\":\"mp-u" + idx + "\",\"quantity\":1}");
                        statuses.add(r.statusCode());
                        if (r.body().contains("QUEUING")) queuing.incrementAndGet();
                        else if (r.body().contains("SOLD_OUT")) soldOut.incrementAndGet();
                        else other.incrementAndGet();
                    } catch (Exception e) {
                        other.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(60, TimeUnit.SECONDS), "跨进程并发超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        check(queuing.get() == stock && soldOut.get() == users - stock && other.get() == 0,
                users + " 用户跨 " + bases.length + " 节点抢 " + stock + " 件应恰好 " + stock + " 成功: queuing="
                        + queuing.get() + " soldOut=" + soldOut.get() + " other=" + other.get());
        System.out.println("MP-FLASH nodes=" + bases.length + " users=" + users + " queuing=" + queuing.get()
                + " soldOut=" + soldOut.get());

        // ---------- 2) 同一用户跨 3 节点并发：只产生 1 条预扣 ----------
        // 用独立活动（activity+1，库存充足）验证同用户幂等语义，避免受上面售罄影响
        long sharedActivity = activity + 1;
        try (MysqlSeckillStore initStore = new MysqlSeckillStore()) {
            try (RespStockStore redis = new RespStockStore("127.0.0.1", 6379)) {
                SeckillService initSvc = new SeckillService(initStore, redis, SeckillService.Fault.NONE);
                initSvc.initActivity(sharedActivity, 10, 0L);
            }
        }
        String sharedUser = "mp-shared-" + System.currentTimeMillis();
        ExecutorService pool2 = Executors.newFixedThreadPool(bases.length);
        List<String> codes = Collections.synchronizedList(new ArrayList<>());
        List<String> reservationNos = Collections.synchronizedList(new ArrayList<>());
        try {
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(bases.length);
            for (String base : bases) {
                pool2.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        HttpResponse<String> r = post(client, base + "/seckill/reserve", sharedActivity,
                                "{\"userId\":\"" + sharedUser + "\",\"quantity\":1}");
                        codes.add(extract(r.body(), "code"));
                        String rno = extract(r.body(), "reservationNo");
                        if (!rno.isEmpty()) reservationNos.add(rno);
                    } catch (Exception e) {
                        codes.add("ERROR:" + e.getClass().getSimpleName());
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(20, TimeUnit.SECONDS), "同用户跨进程并发超时");
        } finally {
            pool2.shutdownNow();
            pool2.awaitTermination(5, TimeUnit.SECONDS);
        }
        boolean allSuccessSemantics = codes.stream().allMatch(c ->
                "QUEUING".equals(c) || "ALREADY_JOINED".equals(c));
        check(allSuccessSemantics && codes.stream().anyMatch("QUEUING"::equals),
                "同用户并发响应应为 QUEUING/ALREADY_JOINED: " + codes);
        long distinct = reservationNos.stream().distinct().count();
        check(distinct == 1, "同一用户跨节点只应产生 1 条预扣: " + reservationNos);
        System.out.println("MP-SAME-USER codes=" + codes + " reservationNos=" + reservationNos);

        // ---------- 3) 共享 MySQL 对账 ----------
        HttpResponse<String> rec = post(client, bases[0] + "/internal/reconcile/" + activity, activity, "");
        check(rec.statusCode() == 200, "对账应 200: " + rec.statusCode());
        System.out.println("MP-RECONCILE " + rec.body());
        check(rec.body().contains("\"diffs\":0"), "跨进程并发后对账应无差异: " + rec.body());
        System.out.println("PASS seckill.SeckillMultiProcessNode: cross-process flash + same-user idempotency + reconcile to shared MySQL/Redis");
    }

    private static HttpResponse<String> post(HttpClient client, String url, long activity, String body)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("X-Activity-Id", String.valueOf(activity))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static String extract(String json, String field) {
        if (json == null) return "";
        String needle = "\"" + field + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        int s = i + needle.length();
        int e = json.indexOf('"', s);
        return e < 0 ? "" : json.substring(s, e);
    }
}
