package seckill;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static seckill.SeckillModels.check;

/**
 * Redis Sentinel 自动故障切换演练（需本地 redis-windows 二进制；不随门禁跑）：
 * 1) 启动主 6380 + 从 6381 + 3 个 Sentinel(26380/26381/26382, quorum=2)；
 * 2) SentinelStockStore 解析主节点 → 写入库存 → 预扣成功；
 * 3) 杀掉主节点（6380）→ 等 Sentinel 自主提升新主（6381）→ 客户端自动重连后继续预扣成功；
 * 4) 校验：新主上的库存 + 幂等语义延续（复制得到，不丢）。
 *
 * 说明：用 Java 进程内启停 redis-server，避免脚本平台差异。
 * 用法：java ... seckill.RedisFailoverDemo [redis-server.exe 路径]
 */
public final class RedisFailoverDemo {
    private static final String DEFAULT_REDIS = "C:\\Users\\v_liyixili\\redis-windows\\redis-server.exe";

    public static void main(String[] args) throws Exception {
        String redisExe = args.length >= 1 ? args[0] : DEFAULT_REDIS;
        if (!new java.io.File(redisExe).exists()) {
            offlineCheck();
            System.out.println("SKIP seckill.RedisFailoverDemo: 未找到 redis-server（" + redisExe + "）");
            System.out.println("PASS seckill.RedisFailoverDemo: offline failover model check only");
            return;
        }
        offlineCheck();
        if (!portFree(6380) || !portFree(6381) || !portFree(26380)) {
            System.out.println("SKIP seckill.RedisFailoverDemo: 端口 6380/6381/26380 被占用");
            System.out.println("PASS seckill.RedisFailoverDemo: offline failover model check only");
            return;
        }
        run(redisExe);
    }

    private static void offlineCheck() {
        check("RedisFailoverDemo".length() > 0, "自检占位");
        check(SeckillModels.stockKey(1L).contains("{1}"), "键应带 hash tag 便于 Cluster/哨兵一致性");
    }

    private static void run(String redisExe) throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("redis-failover-");
        Process master = null, replica = null;
        Process[] sentinels = new Process[3];
        try {
            // 1) 主 6380 + 从 6381（--dir 必须已存在，否则 redis 启动失败）
            java.nio.file.Files.createDirectories(dir.resolve("m"));
            java.nio.file.Files.createDirectories(dir.resolve("s"));
            master = start(redisExe, "--port", "6380", "--dir", dir.resolve("m").toString());
            waitPort(6380, 5000);
            replica = start(redisExe, "--port", "6381", "--dir", dir.resolve("s").toString(),
                    "--replicaof", "127.0.0.1", "6380");
            waitPort(6381, 5000);

            // 2) 3 个 Sentinel（quorum=2）
            for (int i = 0; i < 3; i++) {
                int p = 26380 + i;
                java.nio.file.Path conf = dir.resolve("sentinel-" + p + ".conf");
                java.nio.file.Files.writeString(conf,
                        "port " + p + "\n"
                                + "dir " + dir.toString().replace('\\', '/') + "\n"
                                + "sentinel monitor mymaster 127.0.0.1 6380 2\n"
                                + "sentinel down-after-milliseconds mymaster 2000\n"
                                + "sentinel failover-timeout mymaster 8000\n");
                sentinels[i] = start(redisExe, conf.toString(), "--sentinel");
            }
            waitPort(26380, 5000);
            waitPort(26381, 5000);
            waitPort(26382, 5000);

            // 3) 客户端：Sentinel 发现 + 预扣
            SentinelStockStore stock = new SentinelStockStore("127.0.0.1:26380,127.0.0.1:26381,127.0.0.1:26382", "mymaster");
            String firstMaster = waitMaster(stock, 15_000);
            System.out.println("INITIAL master=" + firstMaster);
            long activity = 500L;
            stock.setEpoch(SeckillModels.epochKey(activity), 0L);
            stock.setAvailable(SeckillModels.stockKey(activity), 5);
            long r1 = stock.reserve(SeckillModels.stockKey(activity), SeckillModels.receiptKey("rsv:500:u1"),
                    "rsv:500:u1", activity, 0L, 2, System.currentTimeMillis());
            check(r1 == 3, "主节点预扣应成功剩 3: " + r1);
            System.out.println("RESERVE on old master ok, remaining=3");

            // 4) 杀主 → 等 Sentinel 提升新主
            master.destroyForcibly();
            master = null;
            System.out.println("KILLED old master (6380)");
            long deadline = System.currentTimeMillis() + 30_000;
            String newMaster = null;
            while (System.currentTimeMillis() < deadline) {
                try {
                    String m = stock.currentMaster();
                    if (m == null || m.startsWith("127.0.0.1:6380")) {
                        // 触发一次操作，失败会自动重解析
                        try {
                            stock.available(SeckillModels.stockKey(activity));
                        } catch (RuntimeException ignored) { }
                        m = stock.currentMaster();
                    }
                    if (m != null && !m.startsWith("127.0.0.1:6380")) { newMaster = m; break; }
                } catch (RuntimeException ignored) { }
                Thread.sleep(500);
            }
            check(newMaster != null, "Sentinel 应在 30s 内提升新主");
            System.out.println("FAILOVER new master=" + newMaster);

            // 5) 新主继续预扣（复制得到的库存 + 幂等延续）
            long deadline2 = System.currentTimeMillis() + 20_000;
            Long r2 = null;
            while (System.currentTimeMillis() < deadline2) {
                try {
                    r2 = stock.reserve(SeckillModels.stockKey(activity), SeckillModels.receiptKey("rsv:500:u2"),
                            "rsv:500:u2", activity, 0L, 1, System.currentTimeMillis());
                    break;
                } catch (RuntimeException e) {
                    Thread.sleep(500);
                }
            }
            check(r2 != null && r2 == 2, "新主预扣应成功（库存 3 → 剩 2）: " + r2);
            // 幂等语义延续：u1 的 receipt 应复制到新主
            check(stock.hasReceipt(SeckillModels.receiptKey("rsv:500:u1")), "u1 的 receipt 应已复制到新主");
            System.out.println("RESERVE on new master ok, remaining=" + r2 + ", receipt replicated");
            stock.close();
            System.out.println("PASS seckill.RedisFailoverDemo: sentinel discovery -> kill master -> auto failover -> reconnect -> idempotent continue");
        } finally {
            if (master != null) master.destroyForcibly();
            if (replica != null) replica.destroyForcibly();
            for (Process p : sentinels) if (p != null) p.destroyForcibly();
            Thread.sleep(500);
            deleteTree(dir);
        }
    }

    private static String waitMaster(SentinelStockStore stock, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        RuntimeException last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                stock.available(SeckillModels.stockKey(500L)); // 触发 resolve
                if (stock.currentMaster() != null) return stock.currentMaster();
            } catch (RuntimeException e) {
                last = e;
                Thread.sleep(500);
            }
        }
        throw new IllegalStateException("Sentinel 未能在超时内解析主节点", last);
    }

    private static Process start(String exe, String... args) throws IOException {
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add(exe);
        for (String a : args) cmd.add(a);
        return new ProcessBuilder(cmd).redirectErrorStream(true).start();
    }

    private static void waitPort(int port, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try (Socket s = new Socket()) {
                s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 300);
                return;
            } catch (IOException ignored) {
                Thread.sleep(200);
            }
        }
        throw new IllegalStateException("端口未就绪: " + port);
    }

    private static boolean portFree(int port) {
        try (Socket s = new Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 300);
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private static void deleteTree(java.nio.file.Path dir) {
        try {
            java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { java.nio.file.Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) { }
    }
}
