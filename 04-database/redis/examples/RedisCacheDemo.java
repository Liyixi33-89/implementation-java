import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class RedisCacheDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Db {
        final Map<String, String> rows = new HashMap<>();
        int reads, writes;
        String get(String id) { reads++; return rows.get(id); }
        void put(String id, String value) { writes++; rows.put(id, value); }
    }

    static final class Cache {
        private record Entry(String value, Long expiresAt) {}

        private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
        final AtomicInteger gets = new AtomicInteger();

        String get(String key, long now) {
            gets.incrementAndGet();
            // 同一个键原子地检查和删除过期条目，不会用旧 TTL 删掉新回填的值。
            Entry entry = entries.computeIfPresent(key, (ignored, current) ->
                    current.expiresAt() != null && current.expiresAt() <= now ? null : current);
            return entry == null ? null : entry.value();
        }

        void set(String key, String value, long now, long ttl) {
            entries.put(key, new Entry(Objects.requireNonNull(value), ttl > 0 ? Math.addExact(now, ttl) : null));
        }
    }

    static final String NULL_MARKER = "__NULL__";

    /** Cache Aside 读路径：命中返回，未命中读库并回填。 */
    static String read(String id, Db db, Cache cache, long now, long ttl) {
        String cached = cache.get(id, now);
        if (cached != null) return NULL_MARKER.equals(cached) ? null : cached;
        String value = db.get(id);
        cache.set(id, value == null ? NULL_MARKER : value, now, value == null ? 60 : ttl);
        return value;
    }

    /** 缓存击穿防护：互斥重建，同一热 key 只允许一个线程回源。 */
    static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    static String readWithMutex(String id, Db db, Cache cache, long now, long ttl) {
        String cached = cache.get(id, now);
        if (cached != null) return cached;
        synchronized (LOCKS.computeIfAbsent(id, k -> new Object())) {
            cached = cache.get(id, now);
            if (cached != null) return cached;
            String value = db.get(id);
            cache.set(id, value, now, ttl);
            return value;
        }
    }

    public static void main(String[] args) throws Exception {
        Db db = new Db();
        db.rows.put("p1", "v1");
        Cache cache = new Cache();

        // 1) Cache Aside：首次回源，第二次命中
        check("v1".equals(read("p1", db, cache, 0, 300)), "首次读应回源");
        int dbReadsAfterFirst = db.reads;
        check("v1".equals(read("p1", db, cache, 1, 300)), "第二次读应命中");
        check(db.reads == dbReadsAfterFirst, "命中时不应访问数据库");

        // 2) 缓存穿透：不存在的 key 每次都打库；空值缓存 + 短 TTL 挡住
        for (int i = 0; i < 5; i++) read("missing-" + i, db, cache, 0, 300);
        check(db.reads == dbReadsAfterFirst + 5, "无空值缓存时每次都会穿透");
        int beforeEmpty = db.reads;
        read("ghost", db, cache, 0, 300);
        read("ghost", db, cache, 1, 300);
        check(db.reads == beforeEmpty + 1, "空值缓存应让第二次不访问数据库");
        check(cache.get("ghost", 1) != null, "缓存中应有空值标记");
        // 空值缓存 TTL 到期后会再次回源
        read("ghost", db, cache, 100, 300);
        check(db.reads == beforeEmpty + 2, "空值 TTL 到期后应再次回源");

        // 覆盖写必须同时替换值和过期策略，不能让新值继承旧 TTL。
        cache.set("refresh", "old", 0, 1);
        cache.set("refresh", "new", 0, -1);
        check("new".equals(cache.get("refresh", 1)), "不带 TTL 的覆盖写应清除旧过期时间");

        // 3) 缓存击穿：热点 key 过期瞬间大量并发回源；互斥重建只回源一次
        Db hotDb = new Db();
        hotDb.rows.put("hot", "hot-value");
        Cache hotCache = new Cache();
        hotCache.set("hot", "old", 0, 1); // now=10 时过期
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        String value = readWithMutex("hot", hotDb, hotCache, 10, 300);
                        if ("hot-value".equals(value)) ok.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            check(pool.awaitTermination(10, TimeUnit.SECONDS), "并发任务超时");
        } finally {
            pool.shutdownNow();
        }
        check(ok.get() == threads, "所有线程都应拿到新值: " + ok.get());
        check(hotDb.reads == 1, "互斥重建应只回源一次: " + hotDb.reads);

        // 4) 缓存雪崩：TTL 随机化，避免大量 key 同时过期
        Random random = new Random(42);
        Set<Long> ttls = new HashSet<>();
        for (int i = 0; i < 100; i++) ttls.add(300L + random.nextInt(30));
        check(ttls.size() > 10, "TTL 应有一定分散度: " + ttls.size());
        check(ttls.stream().allMatch(t -> t >= 300 && t < 330), "TTL 应在 300-330 之间");

        // 5) 热点 key：本地缓存加一层，减少 Redis 访问
        Map<String, String> local = new HashMap<>();
        Map<String, Long> localExpire = new HashMap<>();
        cache.gets.set(0);
        long now = 1000;
        // 第一次读：本地无 → 读 Redis → 写入本地（短 TTL 50ms）
        local.put("p1", read("p1", db, cache, now, 300));
        localExpire.put("p1", now + 50);
        int redisGets = cache.gets.get();
        // 第二次读（仍在 50ms 内）：直接命中本地，不访问 Redis
        String second = localExpire.get("p1") > now ? local.get("p1") : read("p1", db, cache, now, 300);
        check("v1".equals(second) && cache.gets.get() == redisGets, "本地缓存应减少 Redis 访问");

        // 6) 逻辑过期（stale-while-revalidate）：过期后先返回旧值，同时触发重建
        Cache logical = new Cache();
        logical.set("l", "v1", 0, -1); // 不设 TTL，仅靠逻辑过期
        long logicalExpire = 10;
        long logicalNow = 20; // 已过期
        boolean rebuilding = false;
        String first = logical.get("l", logicalNow);
        if (logicalExpire <= logicalNow) {
            rebuilding = true; // 触发后台重建
            logical.set("l", "v2", logicalNow, -1);
        }
        check("v1".equals(first) && rebuilding, "逻辑过期应先返回旧值并触发重建");
        check("v2".equals(logical.get("l", logicalNow + 1)), "重建后应读到新值");

        System.out.println("PASS RedisCacheDemo: cache aside, penetration/empty cache, mutex rebuild, TTL jitter, local cache, logical expire");
    }
}