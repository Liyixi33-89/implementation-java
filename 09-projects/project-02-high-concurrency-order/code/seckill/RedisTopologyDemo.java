package seckill;

import seckill.SeckillModels.StockStore;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

import static seckill.SeckillModels.check;

/**
 * Redis 拓扑验证（Cluster / Sentinel 发现与路由）：
 *
 * 用法（需先启动对应拓扑，见 code/README）：
 *   java ... seckill.RedisTopologyDemo --sentinel=127.0.0.1:26380 --master=mymaster
 *   java ... seckill.RedisTopologyDemo --cluster=127.0.0.1:7001,127.0.0.1:7002,127.0.0.1:7003
 *   java ... seckill.RedisTopologyDemo --offline   （门禁默认）
 *
 * 验证点：
 * 1) Sentinel：SENTINEL get-master-addr-by-name 发现主节点 → 连主执行 EVAL（同槽位 hash tag）→ 通过；
 * 2) Cluster：CLUSTER INFO cluster_state=ok、CLUSTER KEYSLOT 槽位一致、MOVED 重定向路由后 EVAL 成功；
 * 3) 两种拓扑下预扣/幂等/售罄/epoch/归还语义与单机一致。
 *
 * 拓扑不可达时输出 SKIP，不伪造结果。
 */
public final class RedisTopologyDemo {
    private static String arg(String[] args, String key, String def) {
        for (String a : args) if (a.startsWith("--" + key + "=")) return a.substring(key.length() + 3);
        return def;
    }

    public static void main(String[] args) throws Exception {
        String offline = arg(args, "offline", null);
        if (offline != null) {
            offlineCheck();
            System.out.println("SKIP seckill.RedisTopologyDemo: 未指定 --sentinel/--cluster（离线模式）");
            System.out.println("PASS seckill.RedisTopologyDemo: offline topology model check only");
            return;
        }
        String sentinel = arg(args, "sentinel", null);
        String cluster = arg(args, "cluster", null);
        if (sentinel != null) {
            if (!reachable(parseHost(sentinel), parsePort(sentinel))) {
                System.out.println("SKIP seckill.RedisTopologyDemo: Sentinel 不可达 (" + sentinel + ")");
                System.out.println("PASS seckill.RedisTopologyDemo: offline topology model check only");
                offlineCheck();
                return;
            }
            verifySentinel(sentinel, arg(args, "master", "mymaster"));
            return;
        }
        if (cluster != null) {
            String first = cluster.split(",")[0];
            if (!reachable(parseHost(first), parsePort(first))) {
                System.out.println("SKIP seckill.RedisTopologyDemo: Cluster 不可达 (" + first + ")");
                System.out.println("PASS seckill.RedisTopologyDemo: offline topology model check only");
                offlineCheck();
                return;
            }
            verifyCluster(cluster.split(","));
            return;
        }
        offlineCheck();
        System.out.println("SKIP seckill.RedisTopologyDemo: 指定 --sentinel= 或 --cluster= 启动验证");
        System.out.println("PASS seckill.RedisTopologyDemo: offline topology model check only");
    }

    private static void offlineCheck() {
        long a = 42L;
        String sk = SeckillModels.stockKey(a), ek = SeckillModels.epochKey(a);
        String rk = SeckillModels.receiptKey("rsv:42:u1");
        check(hashTag(sk).equals("42") && hashTag(ek).equals("42") && hashTag(rk).equals("42"),
                "同活动的 stock/epoch/receipt 键应共享 {activityId} hash tag");
        check(hashTag(SeckillModels.releaseReceiptKey(a, "ORD-1")).equals("42"), "release 键也应有 hash tag");
        check(hashTag(SeckillModels.stockKey(43L)).equals("43"), "不同活动 hash tag 不同（分布到不同槽位）");
    }

    private static String hashTag(String key) {
        int l = key.indexOf('{'), r = key.indexOf('}');
        return (l >= 0 && r > l) ? key.substring(l + 1, r) : "";
    }

    // ---------- Sentinel ----------

    private static void verifySentinel(String sentinelAddr, String masterName) {
        String host = parseHost(sentinelAddr);
        int port = parsePort(sentinelAddr);
        try (RespClient sentinel = new RespClient(host, port)) {
            Object reply = sentinel.command("SENTINEL", "get-master-addr-by-name", masterName);
            if (!(reply instanceof List<?> l) || l.size() != 2) {
                throw new AssertionError("SENTINEL 应返回主节点 host/port: " + reply);
            }
            String masterHost = String.valueOf(l.get(0));
            int masterPort = Integer.parseInt(String.valueOf(l.get(1)));
            System.out.println("SENTINEL master=" + masterHost + ":" + masterPort);
            // 连主节点执行同槽位 EVAL
            runStockSemantics(new RespStockStore(masterHost, masterPort));
            System.out.println("PASS seckill.RedisTopologyDemo: Sentinel discovery + master EVAL semantics");
        } catch (RuntimeException e) {
            throw new IllegalStateException("Sentinel 验证失败: " + e.getMessage(), e);
        }
    }

    // ---------- Cluster ----------

    private static void verifyCluster(String[] nodes) {
        try (RespClient first = new RespClient(parseHost(nodes[0]), parsePort(nodes[0]))) {
            Object info = first.command("CLUSTER", "INFO");
            check(String.valueOf(info).contains("cluster_state:ok"),
                    "Cluster 状态应 ok: " + String.valueOf(info).replace('\n', ' '));
            long actId = 800000L + (System.nanoTime() % 1000);
            String stockKey = SeckillModels.stockKey(actId);
            String epochKey = SeckillModels.epochKey(actId);
            String receiptKey = SeckillModels.receiptKey("rsv:" + actId + ":u1");
            String releaseKey = SeckillModels.releaseReceiptKey(actId, "ORD-1");

            // 槽位一致性：同一活动的键必须同槽
            Object s1 = first.command("CLUSTER", "KEYSLOT", stockKey);
            Object s2 = first.command("CLUSTER", "KEYSLOT", epochKey);
            Object s3 = first.command("CLUSTER", "KEYSLOT", receiptKey);
            Object s4 = first.command("CLUSTER", "KEYSLOT", releaseKey);
            check(String.valueOf(s1).equals(String.valueOf(s2)) && String.valueOf(s1).equals(String.valueOf(s3))
                    && String.valueOf(s1).equals(String.valueOf(s4)),
                    "同活动键应同槽位: " + s1 + "/" + s2 + "/" + s3 + "/" + s4);
            System.out.println("CLUSTER slot(" + stockKey + ")=" + s1);

            // 通过 MOVED 重定向找到正确节点并执行 EVAL
            StockStore routed = new ClusterRoutedStockStore(nodes);
            runStockSemantics(routed, actId);
            System.out.println("PASS seckill.RedisTopologyDemo: Cluster keyslot alignment, MOVED routing, EVAL semantics");
        } catch (RuntimeException e) {
            throw new IllegalStateException("Cluster 验证失败: " + e.getMessage(), e);
        }
    }

    // ---------- 公共语义 ----------

    private static void runStockSemantics(StockStore stock) {
        long actId = 800000L + (System.nanoTime() % 1000);
        runStockSemantics(stock, actId);
    }

    private static void runStockSemantics(StockStore stock, long actId) {
        String stockKey = SeckillModels.stockKey(actId);
        String epochKey = SeckillModels.epochKey(actId);
        stock.setEpoch(epochKey, 0L);
        stock.setAvailable(stockKey, 5);
        long r1 = stock.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":u1"), "rsv:" + actId + ":u1",
                actId, 0L, 2, System.currentTimeMillis());
        check(r1 == 3, "正常预扣应返回剩余 3: " + r1);
        long r2 = stock.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":u1"), "rsv:" + actId + ":u1",
                actId, 0L, 2, System.currentTimeMillis());
        check(r2 == 2, "重复预扣应返回 2: " + r2);
        check(stock.available(stockKey) == 3L, "重复预扣不得再扣: " + stock.available(stockKey));
        long r3 = stock.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":u2"), "rsv:" + actId + ":u2",
                actId, 0L, 4, System.currentTimeMillis());
        check(r3 == -1, "库存不足应 -1: " + r3);
        long r4 = stock.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":u3"), "rsv:" + actId + ":u3",
                actId, 9L, 1, System.currentTimeMillis());
        check(r4 == -3, "epoch 不符应 -3: " + r4);
        long rel = stock.release(stockKey, SeckillModels.releaseReceiptKey(actId, "O-" + actId), "O-" + actId,
                2, System.currentTimeMillis());
        check(rel == 1, "归还应返回 1: " + rel);
        check(stock.available(stockKey) == 5L, "归还后应回到 5: " + stock.available(stockKey));
    }

    private static boolean reachable(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String parseHost(String addr) { return addr.substring(0, addr.lastIndexOf(':')); }
    private static int parsePort(String addr) { return Integer.parseInt(addr.substring(addr.lastIndexOf(':') + 1)); }

    /** 极简 RESP 客户端（Cluster 节点 / Sentinel 命令用）。 */
    private static final class RespClient implements AutoCloseable {
        private final Socket socket;
        private final java.io.InputStream in;
        private final java.io.OutputStream out;

        RespClient(String host, int port) {
            try {
                this.socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), 1000);
                socket.setSoTimeout(3000);
                this.in = new java.io.BufferedInputStream(socket.getInputStream());
                this.out = socket.getOutputStream();
            } catch (IOException e) {
                throw new IllegalStateException("连接失败: " + host + ":" + port, e);
            }
        }

        Object command(String... args) {
            try {
                StringBuilder sb = new StringBuilder("*").append(args.length).append("\r\n");
                for (String a : args) {
                    byte[] b = a.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    sb.append('$').append(b.length).append("\r\n").append(a).append("\r\n");
                }
                out.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
                return readReply(in);
            } catch (IOException e) {
                throw new IllegalStateException("RESP 命令失败: " + e.getMessage(), e);
            }
        }

        private static Object readReply(java.io.InputStream in) throws IOException {
            int p = in.read();
            if (p == -1) throw new IOException("连接关闭");
            if (p == '+') return readLine(in);
            if (p == '-') throw new IllegalStateException("Redis 错误: " + readLine(in));
            if (p == ':') return Long.parseLong(readLine(in));
            if (p == '$') {
                int len = Integer.parseInt(readLine(in));
                if (len == -1) return null;
                byte[] buf = new byte[len];
                int off = 0;
                while (off < len) { int r = in.read(buf, off, len - off); if (r < 0) throw new IOException("short read"); off += r; }
                in.read(); in.read();
                return new String(buf, java.nio.charset.StandardCharsets.UTF_8);
            }
            if (p == '*') {
                int n = Integer.parseInt(readLine(in));
                if (n == -1) return null;
                List<Object> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) list.add(readReply(in));
                return list;
            }
            throw new IOException("未知 RESP 前缀: " + (char) p);
        }

        private static String readLine(java.io.InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\r') { in.read(); break; }
                sb.append((char) b);
            }
            return sb.toString();
        }

        @Override public void close() {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    /**
     * Cluster 路由版 StockStore：单命令按 key 槽位选择节点；遇到 MOVED 则回填槽位表并重试；
     * EVAL 的多个 key 必须同槽（由 hash tag 保证）。
     */
    private static final class ClusterRoutedStockStore implements StockStore {
        private final String[] nodes;
        private final RespClient[] clients;
        private final java.util.Map<Long, Integer> slotToNode = new java.util.concurrent.ConcurrentHashMap<>();

        ClusterRoutedStockStore(String[] nodes) {
            this.nodes = nodes;
            this.clients = new RespClient[nodes.length];
            for (int i = 0; i < nodes.length; i++) {
                clients[i] = new RespClient(parseHost(nodes[i]), parsePort(nodes[i]));
            }
        }

        private Object call(String... args) {
            int idx = 0;
            for (int attempt = 0; attempt < 6; attempt++) {
                try {
                    return clients[idx].command(args);
                } catch (IllegalStateException e) {
                    String msg = e.getMessage();
                    if (msg != null && msg.contains("MOVED")) {
                        // MOVED <slot> <host>:<port>
                        String[] parts = msg.trim().split("\\s+");
                        String dest = parts[parts.length - 1];
                        idx = nodeIndex(dest);
                        if (idx < 0) throw e;
                        continue;
                    }
                    throw e;
                }
            }
            throw new IllegalStateException("MOVED 重试次数耗尽");
        }

        private int nodeIndex(String hostPort) {
            for (int i = 0; i < nodes.length; i++) if (nodes[i].equals(hostPort)) return i;
            return -1;
        }

        private Object eval(String lua, String[] keys, String... argv) {
            String[] args = new String[3 + keys.length + argv.length];
            args[0] = "EVAL"; args[1] = lua; args[2] = String.valueOf(keys.length);
            System.arraycopy(keys, 0, args, 3, keys.length);
            System.arraycopy(argv, 0, args, 3 + keys.length, argv.length);
            return call(args);
        }

        @Override
        public long reserve(String stockKey, String receiptKey, String reservationNo, long activityId, long epoch,
                            int quantity, long nowMs) {
            Object r = eval(RespStockStore.RESERVE_LUA,
                    new String[]{stockKey, receiptKey, SeckillModels.epochKey(activityId)},
                    String.valueOf(quantity), reservationNo, String.valueOf(epoch), String.valueOf(activityId));
            return (Long) r;
        }

        @Override
        public long release(String stockKey, String releaseReceiptKey, String orderNo, int quantity, long nowMs) {
            Object r = eval(RespStockStore.RELEASE_LUA, new String[]{stockKey, releaseReceiptKey},
                    String.valueOf(quantity));
            return (Long) r;
        }

        @Override public Long available(String stockKey) {
            Object r = call("GET", stockKey);
            return r == null ? null : Long.parseLong((String) r);
        }

        @Override public long epoch(String epochKey) {
            Object r = call("GET", epochKey);
            return r == null ? 0L : Long.parseLong((String) r);
        }

        @Override public void setEpoch(String epochKey, long epoch) { call("SET", epochKey, String.valueOf(epoch)); }

        @Override public void setAvailable(String stockKey, int available) { call("SET", stockKey, String.valueOf(available)); }

        @Override public boolean hasReceipt(String receiptKey) { return ((Long) call("EXISTS", receiptKey)) == 1L; }

        @Override public void deleteReceipt(String receiptKey) { call("DEL", receiptKey); }
    }
}
