package seckill;

import seckill.SeckillModels.StockStore;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Redis Cluster 版 StockStore：
 * - 按 key 的 hash tag 槽位路由到节点（CLUSTER KEYSLOT）；
 * - 遇到 MOVED 重定向 → 回填槽位表并重试；
 * - EVAL 的多键必须同槽（由 {activityId} hash tag 保证）。
 */
public final class ClusterStockStore implements StockStore, AutoCloseable {
    private final String[] nodes;
    private final NodeClient[] clients;
    private final java.util.Map<String, Integer> slotToNode = new java.util.concurrent.ConcurrentHashMap<>();

    public ClusterStockStore(String clusterNodes) {
        this.nodes = clusterNodes.split(",");
        this.clients = new NodeClient[nodes.length];
        for (int i = 0; i < nodes.length; i++) {
            clients[i] = new NodeClient(nodes[i]);
        }
    }

    /** 取一个 key 所属槽位并缓存路由（也可用于诊断）。 */
    public long keySlot(String key) {
        Object r = call("CLUSTER", "KEYSLOT", key);
        return r instanceof Long l ? l : Long.parseLong(String.valueOf(r));
    }

    public String nodeForSlot(long slot) {
        Integer idx = slotToNode.get("s" + slot);
        return idx == null ? null : nodes[idx];
    }

    private Object call(String... args) {
        int idx = 0;
        // 若已有槽位缓存则优先使用（对 GET/SET 单键命令）
        if (args.length >= 2 && (args[0].equals("GET") || args[0].equals("SET") || args[0].equals("EXISTS") || args[0].equals("DEL"))) {
            Integer cached = slotToNode.get("s" + slotOf(args[1]));
            if (cached != null) idx = cached;
        }
        for (int attempt = 0; attempt < 8; attempt++) {
            try {
                return clients[idx].command(args);
            } catch (IllegalStateException e) {
                String msg = e.getMessage();
                if (msg != null && msg.contains("MOVED")) {
                    String[] parts = msg.trim().split("\\s+");
                    String slot = parts[parts.length - 2];
                    String dest = parts[parts.length - 1];
                    int newIdx = nodeIndex(dest);
                    if (newIdx < 0) throw e;
                    slotToNode.put("s" + slot, newIdx);
                    idx = newIdx;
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

    /** Redis CRC16 槽位计算（与 Redis 一致：hash tag 优先）。 */
    static long slotOf(String key) {
        String tag = key;
        int l = key.indexOf('{');
        if (l >= 0) {
            int r = key.indexOf('}', l + 1);
            if (r > l + 1) tag = key.substring(l + 1, r);
        }
        return crc16(tag) & 16383;
    }

    private static int crc16(String s) {
        int crc = 0;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) crc = ((crc & 0x8000) != 0) ? ((crc << 1) ^ 0x1021) & 0xFFFF : (crc << 1) & 0xFFFF;
        }
        return crc & 0xFFFF;
    }

    private Object eval(String lua, String[] keys, String... argv) {
        String[] args = new String[3 + keys.length + argv.length];
        args[0] = "EVAL";
        args[1] = lua;
        args[2] = String.valueOf(keys.length);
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
        Object r = eval(RespStockStore.RELEASE_LUA, new String[]{stockKey, releaseReceiptKey}, String.valueOf(quantity));
        return (Long) r;
    }

    @Override
    public Long available(String stockKey) {
        Object r = call("GET", stockKey);
        return r == null ? null : Long.parseLong((String) r);
    }

    @Override
    public long epoch(String epochKey) {
        Object r = call("GET", epochKey);
        return r == null ? 0L : Long.parseLong((String) r);
    }

    @Override
    public void setEpoch(String epochKey, long epoch) {
        call("SET", epochKey, String.valueOf(epoch));
    }

    @Override
    public void setAvailable(String stockKey, int available) {
        call("SET", stockKey, String.valueOf(available));
    }

    @Override
    public boolean hasReceipt(String receiptKey) {
        return ((Long) call("EXISTS", receiptKey)) == 1L;
    }

    @Override
    public void deleteReceipt(String receiptKey) {
        call("DEL", receiptKey);
    }

    @Override
    public void close() {
        for (NodeClient c : clients) c.close();
    }

    /** 极简 RESP 客户端（节点连接）。 */
    private static final class NodeClient implements AutoCloseable {
        private final String host;
        private final int port;
        private Socket socket;
        private InputStream in;
        private OutputStream out;

        NodeClient(String hostPort) {
            this.host = hostPort.substring(0, hostPort.lastIndexOf(':'));
            this.port = Integer.parseInt(hostPort.substring(hostPort.lastIndexOf(':') + 1));
        }

        private void connect() throws IOException {
            if (socket != null && !socket.isClosed()) return;
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 1000);
            socket.setSoTimeout(3000);
            in = new BufferedInputStream(socket.getInputStream());
            out = socket.getOutputStream();
        }

        synchronized Object command(String... args) {
            try {
                connect();
                StringBuilder sb = new StringBuilder("*").append(args.length).append("\r\n");
                for (String a : args) {
                    byte[] b = a.getBytes(StandardCharsets.UTF_8);
                    sb.append('$').append(b.length).append("\r\n").append(a).append("\r\n");
                }
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                return readReply(in);
            } catch (IOException e) {
                closeQuietly();
                throw new IllegalStateException("Redis 命令失败: " + e.getMessage(), e);
            }
        }

        private static Object readReply(InputStream in) throws IOException {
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
                while (off < len) {
                    int r = in.read(buf, off, len - off);
                    if (r < 0) throw new IOException("short read");
                    off += r;
                }
                in.read();
                in.read();
                return new String(buf, StandardCharsets.UTF_8);
            }
            if (p == '*') {
                int n = Integer.parseInt(readLine(in));
                if (n == -1) return null;
                List<Object> items = new ArrayList<>(n);
                for (int i = 0; i < n; i++) items.add(readReply(in));
                return items;
            }
            throw new IOException("未知 RESP 前缀: " + (char) p);
        }

        private static String readLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\r') { in.read(); break; }
                sb.append((char) b);
            }
            return sb.toString();
        }

        private void closeQuietly() {
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            socket = null;
        }

        @Override public void close() { closeQuietly(); }
    }

    /** 离线自检：hash tag 槽位计算一致性（与 Redis CLUSTER KEYSLOT 对齐）。 */
    public static void main(String[] args) {
        long s1 = slotOf("seckill:{42}:stock");
        long s2 = slotOf("seckill:{42}:epoch");
        long s3 = slotOf("seckill:{42}:receipt:rsv:42:u1");
        long s4 = slotOf("seckill:{42}:release:ORD-1");
        if (s1 != s2 || s1 != s3 || s1 != s4) throw new AssertionError("同活动 hash tag 应同槽位");
        if (slotOf("seckill:{42}:stock") == slotOf("seckill:{43}:stock")) throw new AssertionError("不同活动应不同槽位");
        if (slotOf("foo{bar}zap") != slotOf("bar")) throw new AssertionError("hash tag 规则应只取 {} 内内容");
        System.out.println("SKIP seckill.ClusterStockStore: 需真实 Cluster 才有网络交互");
        System.out.println("PASS seckill.ClusterStockStore: offline CRC16 slot/hash-tag check");
    }
}
