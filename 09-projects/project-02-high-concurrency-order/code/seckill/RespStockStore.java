package seckill;

import seckill.SeckillModels.StockStore;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 真实 Redis 适配器：JDK 原生 Socket 实现 RESP 协议，通过 EVAL 执行 docs/03 §3.6 的 Lua 脚本。
 * 零第三方依赖；仅在显式连接时使用，默认门禁走 InMemoryStockStore。
 */
public final class RespStockStore implements StockStore, AutoCloseable {
    /** 预扣 Lua：与 docs/03 §3.6 一致（去重、epoch、库存不足、未初始化）。 */
    static final String RESERVE_LUA =
            "if redis.call('EXISTS', KEYS[2]) == 1 then return 2 end " +
            "local epoch = tonumber(redis.call('GET', KEYS[3]) or '0') " +
            "if epoch ~= tonumber(ARGV[3]) then return -3 end " +
            "local stock = tonumber(redis.call('GET', KEYS[1]) or '-1') " +
            "if stock < 0 then return -2 end " +
            "if stock < tonumber(ARGV[1]) then return -1 end " +
            "redis.call('DECRBY', KEYS[1], ARGV[1]) " +
            "redis.call('SET', KEYS[2], ARGV[2]..':'..ARGV[1]..':'..ARGV[3], 'EX', 86400) " +
            "return stock - tonumber(ARGV[1])";

    /** 归还 Lua：按动作号去重（补偿可重入）。 */
    static final String RELEASE_LUA =
            "if redis.call('EXISTS', KEYS[2]) == 1 then return 0 end " +
            "redis.call('INCRBY', KEYS[1], ARGV[1]) " +
            "redis.call('SET', KEYS[2], ARGV[1], 'EX', 86400) " +
            "return 1";

    private final String host;
    private final int port;
    private Socket socket;
    private InputStream in;
    private OutputStream out;

    public RespStockStore(String host, int port) {
        this.host = host;
        this.port = port;
    }

    private void connect() throws IOException {
        if (socket != null && !socket.isClosed()) return;
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 1000);
        socket.setSoTimeout(2000);
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    private synchronized Object command(String... args) {
        try {
            connect();
            writeCommand(out, args);
            out.flush();
            return readReply(in);
        } catch (IOException e) {
            closeQuietly();
            throw new IllegalStateException("Redis 命令失败: " + e.getMessage(), e);
        }
    }

    private static void writeCommand(OutputStream target, String... args) throws IOException {
        StringBuilder sb = new StringBuilder("*").append(args.length).append("\r\n");
        for (String arg : args) {
            byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
            sb.append('$').append(bytes.length).append("\r\n").append(arg).append("\r\n");
        }
        target.write(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Object readReply(InputStream in) throws IOException {
        int prefix = in.read();
        if (prefix == -1) throw new IOException("连接被关闭");
        switch (prefix) {
            case '+': return readLine(in);
            case '-': throw new IllegalStateException("Redis 错误: " + readLine(in));
            case ':': return Long.parseLong(readLine(in));
            case '$': {
                int len = Integer.parseInt(readLine(in));
                if (len == -1) return null;
                byte[] buf = new byte[len];
                int off = 0;
                while (off < len) {
                    int r = in.read(buf, off, len - off);
                    if (r < 0) throw new IOException("short read");
                    off += r;
                }
                readCrlf(in);
                return new String(buf, StandardCharsets.UTF_8);
            }
            case '*': {
                int count = Integer.parseInt(readLine(in));
                if (count == -1) return null;
                List<Object> items = new ArrayList<>(count);
                for (int i = 0; i < count; i++) items.add(readReply(in));
                return items;
            }
            default: throw new IOException("未知 RESP 前缀: " + (char) prefix);
        }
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

    private static void readCrlf(InputStream in) throws IOException {
        in.read();
        in.read();
    }

    private long toLong(Object reply) {
        if (reply instanceof Long l) return l;
        if (reply instanceof String s) return Long.parseLong(s);
        throw new IllegalStateException("期望整数回复: " + reply);
    }

    @Override
    public long reserve(String stockKey, String receiptKey, String reservationNo, long activityId, long epoch,
                        int quantity, long nowMs) {
        // Cluster 兼容：stock / receipt / epoch 三键共用 {activityId} hash tag，落同一 slot
        String epochKey = SeckillModels.epochKey(activityId);
        Object reply = command("EVAL", RESERVE_LUA, "3", stockKey, receiptKey, epochKey,
                String.valueOf(quantity), reservationNo, String.valueOf(epoch), String.valueOf(activityId));
        return toLong(reply);
    }

    @Override
    public long release(String stockKey, String releaseReceiptKey, String orderNo, int quantity, long nowMs) {
        Object reply = command("EVAL", RELEASE_LUA, "2", stockKey, releaseReceiptKey, String.valueOf(quantity));
        return toLong(reply);
    }

    @Override
    public Long available(String stockKey) {
        Object reply = command("GET", stockKey);
        return reply == null ? null : Long.parseLong((String) reply);
    }

    @Override
    public long epoch(String epochKey) {
        Object reply = command("GET", epochKey);
        return reply == null ? 0L : Long.parseLong((String) reply);
    }

    @Override
    public void setEpoch(String epochKey, long epoch) {
        command("SET", epochKey, String.valueOf(epoch));
    }

    @Override
    public void setAvailable(String stockKey, int available) {
        command("SET", stockKey, String.valueOf(available));
    }

    @Override
    public boolean hasReceipt(String receiptKey) {
        return toLong(command("EXISTS", receiptKey)) == 1L;
    }

    @Override
    public void deleteReceipt(String receiptKey) {
        command("DEL", receiptKey);
    }

    @Override
    public synchronized void close() { closeQuietly(); }

    private void closeQuietly() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        socket = null;
    }

    /**
     * 冒烟入口（默认跑离线 RESP 编解码校验；可选连接真实 Redis 验证 Lua）：
     *   java 09-projects/project-02-high-concurrency-order/code/seckill/RespStockStore.java [host port]
     *   java ... --offline  → 仅离线
     * Redis 不可达时只输出 SKIP 与 offline 通过标记，不伪造 Lua 结果。
     */
    public static void main(String[] args) {
        String host = args.length >= 1 ? args[0] : "127.0.0.1";
        int port = args.length >= 2 ? Integer.parseInt(args[1]) : 6379;
        boolean offline = args.length >= 3 && "--offline".equals(args[2]);

        try {
            // 1) 离线确定性：RESP 回复解析 + 命令编码
            expect(Long.valueOf(3).equals(readReply(new ByteArrayInputStream(":3\r\n".getBytes(StandardCharsets.UTF_8)))),
                    "整数回复解析");
            expect(Long.valueOf(-3).equals(readReply(new ByteArrayInputStream(":-3\r\n".getBytes(StandardCharsets.UTF_8)))),
                    "负整数回复解析");
            expect("PONG".equals(readReply(new ByteArrayInputStream("+PONG\r\n".getBytes(StandardCharsets.UTF_8)))),
                    "简单字符串解析");
            expect(readReply(new ByteArrayInputStream("$-1\r\n".getBytes(StandardCharsets.UTF_8))) == null,
                    "批量空回复应解析为 null");
            Object array = readReply(new ByteArrayInputStream("*2\r\n$1\r\na\r\n:2\r\n".getBytes(StandardCharsets.UTF_8)));
            expect(array instanceof List<?> l && l.size() == 2 && "a".equals(l.get(0))
                    && Long.valueOf(2).equals(l.get(1)), "数组回复解析");
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            writeCommand(encoded, "EVAL", "return 1");
            expect("*2\r\n$4\r\nEVAL\r\n$8\r\nreturn 1\r\n".equals(encoded.toString(StandardCharsets.UTF_8)),
                    "命令编码");
        } catch (IOException e) {
            throw new AssertionError("离线 RESP 解析失败", e);
        }

        if (offline) {
            System.out.println("SKIP seckill.RespStockStore: --offline");
            System.out.println("PASS seckill.RespStockStore: offline RESP codec only");
            return;
        }

        long actId = 900000L + (System.nanoTime() % 1000);
        // 同一活动的所有键共享 {activityId} hash tag → 落同一 slot，Cluster 模式下 EVAL 才能执行
        String stockKey = SeckillModels.stockKey(actId);
        String epochKey = SeckillModels.epochKey(actId);
        String missingStock = SeckillModels.stockKey(actId + 1);
        try (RespStockStore store = new RespStockStore(host, port)) {
            try {
                System.out.println("Redis PONG=" + store.command("PING"));
            } catch (RuntimeException unavailable) {
                System.out.println("SKIP seckill.RespStockStore: Redis 不可达 (" + unavailable.getMessage() + ")");
                System.out.println("PASS seckill.RespStockStore: offline RESP codec only");
                return;
            }
            store.setEpoch(epochKey, 0L);
            store.setAvailable(stockKey, 5);
            expect(store.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":r1"), "r1", actId, 0L, 2,
                    System.currentTimeMillis()) == 3, "正常预扣应返回剩余 3");
            expect(store.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":r1"), "r1", actId, 0L, 2,
                    System.currentTimeMillis()) == 2, "重复预扣应返回 2");
            expect(store.available(stockKey) == 3L, "重复预扣不得再扣");
            expect(store.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":r3"), "r3", actId, 0L, 4,
                    System.currentTimeMillis()) == -1, "库存不足应返回 -1");
            expect(store.reserve(stockKey, SeckillModels.receiptKey("rsv:" + actId + ":r4"), "r4", actId, 7L, 1,
                    System.currentTimeMillis()) == -3, "epoch 不匹配应返回 -3");
            expect(store.reserve(missingStock, SeckillModels.receiptKey("rsv:" + (actId + 1) + ":r5"), "r5", actId + 1, 0L, 1,
                    System.currentTimeMillis()) == -2, "活动未初始化应返回 -2");
            long rel1 = store.release(stockKey, SeckillModels.releaseReceiptKey(actId, "o1"), "o1", 2, System.currentTimeMillis());
            long rel2 = store.release(stockKey, SeckillModels.releaseReceiptKey(actId, "o1"), "o1", 2, System.currentTimeMillis());
            expect(rel1 == 1 && rel2 == 0, "归还应先 1 后 0");
            expect(store.available(stockKey) == 5L, "归还后应回到 5");
            store.command("DEL", stockKey, epochKey,
                    SeckillModels.receiptKey("rsv:" + actId + ":r1"),
                    SeckillModels.receiptKey("rsv:" + actId + ":r3"),
                    SeckillModels.receiptKey("rsv:" + actId + ":r4"),
                    SeckillModels.releaseReceiptKey(actId, "o1"));
            System.out.println("PASS seckill.RespStockStore: real Redis RESP + Lua reserve/idempotent/soldout/epoch/uninit/release");
        }
    }

    private static void expect(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
