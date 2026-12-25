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
 * 带 Sentinel 自动发现与故障切换重连的 StockStore：
 * - 通过 SENTINEL get-master-addr-by-name 解析当前主节点；
 * - 命令失败（连接断开 / READONLY 旧主）时重新向 Sentinel 解析主节点并重试（最多 3 次）；
 * - 故障切换后自动切到新主，不丢幂等语义（新主由复制得到 stock/epoch/receipt）。
 *
 * 用法：new SentinelStockStore("127.0.0.1:26380", "mymaster")，或 "s1,s2" 多 Sentinel。
 */
public final class SentinelStockStore implements StockStore, AutoCloseable {
    private static final int MAX_RETRY = 3;

    private final String[] sentinels;
    private final String masterName;
    private volatile RespStockStore delegate;
    private volatile String masterHost;
    private volatile int masterPort;

    public SentinelStockStore(String sentinelAddrs, String masterName) {
        this.sentinels = sentinelAddrs.split(",");
        this.masterName = masterName;
    }

    /** 当前解析到的主节点地址（host:port）；未解析时为 null。 */
    public String currentMaster() { return masterHost == null ? null : masterHost + ":" + masterPort; }

    private RespStockStore delegateOrResolve() {
        RespStockStore d = delegate;
        if (d != null) return d;
        synchronized (this) {
            if (delegate == null) {
                resolveMaster();
                delegate = new RespStockStore(masterHost, masterPort);
            }
            return delegate;
        }
    }

    private void resolveMaster() {
        RuntimeException last = null;
        for (String s : sentinels) {
            String host = s.substring(0, s.lastIndexOf(':'));
            int port = Integer.parseInt(s.substring(s.lastIndexOf(':') + 1));
            try (RespClient c = new RespClient(host, port)) {
                Object reply = c.command("SENTINEL", "get-master-addr-by-name", masterName);
                if (reply instanceof List<?> l && l.size() == 2) {
                    masterHost = String.valueOf(l.get(0));
                    masterPort = Integer.parseInt(String.valueOf(l.get(1)));
                    return;
                }
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw new IllegalStateException("Sentinel 无法解析主节点: " + masterName
                + (last == null ? "" : " (" + last.getMessage() + ")"));
    }

    private synchronized void failoverAndReconnect() {
        RespStockStore old = delegate;
        delegate = null;
        if (old != null) old.close();
        resolveMaster();
        delegate = new RespStockStore(masterHost, masterPort);
    }

    private <T> T execute(java.util.function.Supplier<T> op) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            try {
                return op.get();
            } catch (RuntimeException e) {
                last = e;
                String msg = String.valueOf(e.getMessage());
                boolean staleMaster = msg.contains("READONLY") || msg.contains("Redis 命令失败")
                        || msg.contains("连接被关闭") || msg.contains("Connection refused")
                        || msg.contains("short read");
                if (!staleMaster) throw e;
                failoverAndReconnect();
            }
        }
        throw last == null ? new IllegalStateException("SentinelStockStore 重试耗尽") : last;
    }

    @Override
    public long reserve(String stockKey, String receiptKey, String reservationNo, long activityId, long epoch,
                        int quantity, long nowMs) {
        return execute(() -> delegateOrResolve().reserve(stockKey, receiptKey, reservationNo, activityId, epoch, quantity, nowMs));
    }

    @Override
    public long release(String stockKey, String releaseReceiptKey, String orderNo, int quantity, long nowMs) {
        return execute(() -> delegateOrResolve().release(stockKey, releaseReceiptKey, orderNo, quantity, nowMs));
    }

    @Override
    public Long available(String stockKey) {
        return execute(() -> delegateOrResolve().available(stockKey));
    }

    @Override
    public long epoch(String epochKey) {
        return execute(() -> delegateOrResolve().epoch(epochKey));
    }

    @Override
    public void setEpoch(String epochKey, long epoch) {
        execute(() -> { delegateOrResolve().setEpoch(epochKey, epoch); return null; });
    }

    @Override
    public void setAvailable(String stockKey, int available) {
        execute(() -> { delegateOrResolve().setAvailable(stockKey, available); return null; });
    }

    @Override
    public boolean hasReceipt(String receiptKey) {
        return execute(() -> delegateOrResolve().hasReceipt(receiptKey));
    }

    @Override
    public void deleteReceipt(String receiptKey) {
        execute(() -> { delegateOrResolve().deleteReceipt(receiptKey); return null; });
    }

    @Override
    public synchronized void close() {
        if (delegate != null) delegate.close();
        delegate = null;
    }

    /** 离线自检入口（门禁默认）：不联网，只验证构造与主节点名解析约定。 */
    public static void main(String[] args) {
        SentinelStockStore s = new SentinelStockStore("127.0.0.1:26380", "mymaster");
        if (!"mymaster".equals(s.masterName)) throw new AssertionError("masterName 应保存");
        if (!"127.0.0.1:26380".equals(s.sentinels[0])) throw new AssertionError("sentinel 地址应保存");
        if (s.currentMaster() != null) throw new AssertionError("未解析前 currentMaster 应为 null");
        SentinelStockStore multi = new SentinelStockStore("127.0.0.1:26380,127.0.0.1:26381", "mymaster");
        if (multi.sentinels.length != 2) throw new AssertionError("应支持逗号分隔多 Sentinel");
        System.out.println("SKIP seckill.SentinelStockStore: 需真实 Sentinel 才能解析主节点");
        System.out.println("PASS seckill.SentinelStockStore: offline constructor/parse check only");
    }

    /** 极简 RESP 客户端（仅用于向 Sentinel 发命令）。 */
    private static final class RespClient implements AutoCloseable {
        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        RespClient(String host, int port) {
            try {
                this.socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), 1000);
                socket.setSoTimeout(3000);
                this.in = new BufferedInputStream(socket.getInputStream());
                this.out = socket.getOutputStream();
            } catch (IOException e) {
                throw new IllegalStateException("连接 Sentinel 失败: " + host + ":" + port, e);
            }
        }

        Object command(String... args) {
            try {
                StringBuilder sb = new StringBuilder("*").append(args.length).append("\r\n");
                for (String a : args) {
                    byte[] b = a.getBytes(StandardCharsets.UTF_8);
                    sb.append('$').append(b.length).append("\r\n").append(a).append("\r\n");
                }
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                return readReply(in);
            } catch (IOException e) {
                throw new IllegalStateException("Sentinel 命令失败: " + e.getMessage(), e);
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
                List<Object> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) list.add(readReply(in));
                return list;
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

        @Override
        public void close() {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
