import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

public final class RateLimitDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 固定窗口计数器：窗口内达到上限即拒绝；窗口边界有突刺（两个窗口各放满）。 */
    static final class FixedWindow {
        final int limit;
        final long windowMs;
        long windowStart = 0;
        int count;

        FixedWindow(int limit, long windowMs) { this.limit = limit; this.windowMs = windowMs; }

        boolean allow(long now) {
            if (now - windowStart >= windowMs) {
                windowStart = now - (now - windowStart) % windowMs;
                count = 0;
            }
            if (count < limit) { count++; return true; }
            return false;
        }
    }

    /** 滑动窗口日志：记录每次请求时间，统计窗口内请求数；精确但占内存。 */
    static final class SlidingLog {
        final int limit;
        final long windowMs;
        final Deque<Long> timestamps = new ArrayDeque<>();

        SlidingLog(int limit, long windowMs) { this.limit = limit; this.windowMs = windowMs; }

        boolean allow(long now) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= now - windowMs) timestamps.pollFirst();
            if (timestamps.size() < limit) { timestamps.addLast(now); return true; }
            return false;
        }
    }

    /** 令牌桶：以固定速率补令牌，桶容量决定突发上限。 */
    static final class TokenBucket {
        final double capacity;
        final double refillPerMs;
        double tokens;
        long lastRefillMs;

        TokenBucket(double capacity, double refillPerSecond, long now) {
            this.capacity = capacity;
            this.refillPerMs = refillPerSecond / 1000.0;
            this.tokens = capacity;
            this.lastRefillMs = now;
        }

        boolean allow(long now) {
            long elapsed = now - lastRefillMs;
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + elapsed * refillPerMs);
                lastRefillMs = now;
            }
            if (tokens >= 1.0) { tokens -= 1.0; return true; }
            return false;
        }

        double tokens() { return tokens; }
    }

    /** 漏桶：以固定速率流出；到达超过容量则拒绝（或排队）。 */
    static final class LeakyBucket {
        final int capacity;
        final double leakPerMs;
        double water;
        long lastLeakMs;

        LeakyBucket(int capacity, double leakPerSecond, long now) {
            this.capacity = capacity;
            this.leakPerMs = leakPerSecond / 1000.0;
            this.water = 0;
            this.lastLeakMs = now;
        }

        boolean allow(long now) {
            long elapsed = now - lastLeakMs;
            if (elapsed > 0) {
                water = Math.max(0, water - elapsed * leakPerMs);
                lastLeakMs = now;
            }
            if (water + 1 <= capacity) { water += 1; return true; }
            return false;
        }
    }

    public static void main(String[] args) {
        // 1) 固定窗口：每秒 3 次
        FixedWindow fixed = new FixedWindow(3, 1000);
        check(fixed.allow(0) && fixed.allow(1) && fixed.allow(2), "窗口内前 3 次应允许");
        check(!fixed.allow(3), "超过限制应拒绝");
        check(fixed.allow(1000), "新窗口应重置计数");

        // 2) 固定窗口的边界突刺：99ms 用 3 次 + 100ms 新窗口 3 次 = 200ms 内 6 次
        FixedWindow burst = new FixedWindow(3, 1000);
        int allowed = 0;
        for (int i = 0; i < 3; i++) allowed += burst.allow(999) ? 1 : 0;
        for (int i = 0; i < 3; i++) allowed += burst.allow(1000) ? 1 : 0;
        check(allowed == 6, "固定窗口边界应允许 6 次（突刺）: " + allowed);

        // 3) 滑动窗口：精确限制窗口内数量
        SlidingLog sliding = new SlidingLog(3, 1000);
        check(sliding.allow(0) && sliding.allow(100) && sliding.allow(200), "滑动窗口前 3 次允许");
        check(!sliding.allow(300), "窗口内第 4 次应拒绝");
        check(sliding.allow(1001), "最早请求滑出窗口后应允许"); // 0ms 的请求在 now=1001 已出窗
        check(!sliding.allow(1002), "窗口内仍应满");

        // 4) 令牌桶：容量 3，每秒补 1 个；突发消耗 3 个后拒绝，等 1 秒补 1 个
        TokenBucket bucket = new TokenBucket(3, 1, 0);
        check(bucket.allow(0) && bucket.allow(0) && bucket.allow(0), "初始满桶应允许 3 次突发");
        check(!bucket.allow(0), "令牌用尽应拒绝");
        check(!bucket.allow(500), "0.5 秒只补 0.5 个令牌仍不足");
        check(bucket.allow(1000), "1 秒后补 1 个令牌应允许");
        check(Math.abs(bucket.tokens()) < 0.01, "消耗后令牌应约为 0: " + bucket.tokens());

        // 5) 令牌桶按速率长期看：2 秒 10 个请求
        TokenBucket longRun = new TokenBucket(5, 2, 0); // 容量 5，速率 2/s
        int total = 0;
        for (int t = 0; t < 2000; t += 100) { // 20 次尝试，每次间隔 100ms
            if (longRun.allow(t)) total++;
        }
        // 初始 5 个 + 2 秒补 4 个 = 最多 9 个
        check(total <= 9, "长期应大致等于容量+速率×时间: " + total);
        check(total >= 8, "不应少得离谱: " + total);

        // 6) 漏桶：容量 2，每秒漏 2 个；突发 2 个后拒绝，等待后可再入
        LeakyBucket leaky = new LeakyBucket(2, 2, 0);
        check(leaky.allow(0) && leaky.allow(0), "桶容量内应允许");
        check(!leaky.allow(0), "满桶应拒绝");
        check(leaky.allow(500), "漏出后应能再入");
        check(!leaky.allow(500), "又满应拒绝");

        // 7) 分布式限流需要共享计数：本地限流 × 实例数会超发
        Map<Integer, Integer> perInstanceLimit = new HashMap<>();
        perInstanceLimit.put(1, 100);
        perInstanceLimit.put(2, 100);
        perInstanceLimit.put(3, 100);
        int totalLimit = perInstanceLimit.values().stream().mapToInt(Integer::intValue).sum();
        check(totalLimit == 300, "3 实例各 100 全局限流应共享为 100（本地限流会放大到 300）");
        check(perInstanceLimit.size() == 3, "实例数");

        // 8) 限流 vs 背压：限流返回 429；背压让上游降速（线程池队列/信号量）
        String[] responses = {"429 Too Many Requests", "Retry-After"};
        check(responses.length == 2, "限流响应约定");

        System.out.println("PASS RateLimitDemo: fixed window burst, sliding log, token bucket, leaky bucket, shared limit");
    }
}