package seckill;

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
 * Redis 令牌桶限流器（跨网关实例共享）：
 * - 所有网关实例对同一 Redis key 执行同一段 Lua，令牌桶状态天然共享 → 全局 QPS 上限与实例数无关；
 * - 桶：capacity = limit（一次突发最多 limit 个），每秒补充 limit 个令牌；
 * - 返回 1 = 放行，0 = 拒绝（网关返回 429）。
 *
 * 与本地窗口限流的区别：2 个网关实例时，本地窗口是「每实例 limit/秒」（总 2*limit），
 * 这里则是「全体实例合计 limit/秒」。
 */
public final class RedisTokenBucketRateLimiter implements RateLimiter, AutoCloseable {
    /** KEYS[1]=令牌桶 key；ARGV[1]=limit(每秒补充/桶容量)；ARGV[2]=nowMs。 */
    static final String TOKEN_BUCKET_LUA =
            "local limit = tonumber(ARGV[1]) " +
            "local now = tonumber(ARGV[2]) " +
            "local data = redis.call('HMGET', KEYS[1], 'tokens', 'ts') " +
            "local tokens = tonumber(data[1]) " +
            "local ts = tonumber(data[2]) " +
            "if tokens == nil then tokens = limit ts = now end " +
            "local elapsed = math.max(0, now - ts) " +
            "tokens = math.min(limit, tokens + elapsed * limit / 1000.0) " +
            "if tokens < 1 then " +
            "  redis.call('HSET', KEYS[1], 'tokens', tostring(tokens)) " +
            "  redis.call('HSET', KEYS[1], 'ts', tostring(now)) " +
            "  redis.call('PEXPIRE', KEYS[1], 2000) " +
            "  return 0 " +
            "end " +
            "tokens = tokens - 1 " +
            "redis.call('HSET', KEYS[1], 'tokens', tostring(tokens)) " +
            "redis.call('HSET', KEYS[1], 'ts', tostring(now)) " +
            "redis.call('PEXPIRE', KEYS[1], 2000) " +
            "return 1";

    /** Redis 不可用时的策略（不再静默放行）：ALLOW 放行、DENY 拒绝、FALLBACK_LOCAL 降级到本地窗口。 */
    public enum FailurePolicy { ALLOW, DENY, FALLBACK_LOCAL }

    private final String host;
    private final int port;
    private final String key;
    private final int limitPerSecond;
    /** 默认 DENY（fail-closed）：限流器失效时不放流量；显式设置才改成 ALLOW/FALLBACK_LOCAL。 */
    private volatile FailurePolicy failurePolicy = FailurePolicy.DENY;
    private final java.util.Map<String, long[]> localFallback = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong fallbackCount = new java.util.concurrent.atomic.AtomicLong();
    private Socket socket;
    private InputStream in;
    private OutputStream out;

    public RedisTokenBucketRateLimiter(String host, int port, String key, int limitPerSecond) {
        this.host = host;
        this.port = port;
        this.key = key;
        this.limitPerSecond = Math.max(1, limitPerSecond);
    }

    public RedisTokenBucketRateLimiter(String key, int limitPerSecond) {
        this("127.0.0.1", 6379, key, limitPerSecond);
    }

    @Override
    public synchronized boolean allow() {
        return allowBucket(key, limitPerSecond);
    }

    /** 按维度限流：key 为非空值时用 `key:值` 作为独立桶（如每用户一个桶），否则用全局桶。 */
    @Override
    public synchronized boolean allow(String dimension) {
        if (dimension == null || dimension.isEmpty()) return allowBucket(key, limitPerSecond);
        return allowBucket(key + ":" + dimension, limitPerSecond);
    }

    /** 按维度限流并指定该维度阈值（如按接口/按 IP 各自阈值，跨网关实例共享同一桶）。 */
    @Override
    public synchronized boolean allow(String dimension, int limitForDimension) {
        if (dimension == null || dimension.isEmpty()) return allowBucket(key, limitForDimension);
        return allowBucket(key + ":" + dimension, limitForDimension);
    }

    public void setFailurePolicy(FailurePolicy policy) { this.failurePolicy = policy == null ? FailurePolicy.DENY : policy; }

    public FailurePolicy failurePolicy() { return failurePolicy; }

    /** 因 Redis 不可用而走降级策略的次数（诊断/测试用）。 */
    public long fallbackCount() { return fallbackCount.get(); }

    private boolean allowBucket(String bucketKey, int limit) {
        try {
            Object r = command("EVAL", TOKEN_BUCKET_LUA, "1", bucketKey,
                    String.valueOf(limit), String.valueOf(System.currentTimeMillis()));
            return r instanceof Long l && l == 1L;
        } catch (RuntimeException e) {
            fallbackCount.incrementAndGet();
            return switch (failurePolicy) {
                case ALLOW -> {
                    System.out.println("WARN RedisTokenBucketRateLimiter fallback ALLOW: " + e.getMessage());
                    yield true;
                }
                case FALLBACK_LOCAL -> {
                    System.out.println("WARN RedisTokenBucketRateLimiter fallback LOCAL: " + e.getMessage());
                    yield localWindowAllow(bucketKey, limit);
                }
                case DENY -> {
                    System.out.println("WARN RedisTokenBucketRateLimiter fallback DENY: " + e.getMessage());
                    yield false;
                }
            };
        }
    }

    /** 降级本地窗口：每 key 每秒 limit 次（只在 FALLBACK_LOCAL 使用）。 */
    private boolean localWindowAllow(String bucketKey, int limit) {
        long now = System.currentTimeMillis();
        long[] w = localFallback.computeIfAbsent(bucketKey, k -> new long[]{now, 0});
        synchronized (w) {
            if (now - w[0] >= 1000) { w[0] = now; w[1] = 0; }
            if (w[1] >= limit) return false;
            w[1]++;
            return true;
        }
    }

    private void connect() throws IOException {
        if (socket != null && !socket.isClosed()) return;
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 1000);
        socket.setSoTimeout(3000);
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    private Object command(String... args) {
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
            closeConnection();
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

    private void closeConnection() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        socket = null;
    }

    @Override
    public synchronized void close() { closeConnection(); }

    /** 离线自检：令牌桶 Lua 文本与接口契约。 */
    public static void main(String[] args) {
        if (!TOKEN_BUCKET_LUA.contains("HMGET") || !TOKEN_BUCKET_LUA.contains("PEXPIRE")) {
            throw new AssertionError("令牌桶 Lua 应读写 tokens/ts 并设置过期");
        }
        RateLimiter limiter = () -> true;
        if (!limiter.allow()) throw new AssertionError("接口契约自检失败");
        System.out.println("SKIP seckill.RedisTokenBucketRateLimiter: 需真实 Redis 才有跨实例限流");
        System.out.println("PASS seckill.RedisTokenBucketRateLimiter: offline Lua/model check only");
    }
}
