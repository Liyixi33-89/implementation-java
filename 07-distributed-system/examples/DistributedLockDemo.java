import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class DistributedLockDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟 Redis：SET key value NX PX ttl 的原子语义 + Lua 比较后删除。 */
    static final class FakeRedis {
        final Map<String, String> values = new HashMap<>();
        final Map<String, Long> expiresAt = new HashMap<>();

        String get(String key, long now) {
            Long at = expiresAt.get(key);
            if (at != null && at <= now) { values.remove(key); expiresAt.remove(key); return null; }
            return values.get(key);
        }

        /** SET key value NX PX ttl：存在则失败（返回 false）。 */
        boolean setNx(String key, String value, long ttlMs, long now) {
            if (get(key, now) != null) return false;
            values.put(key, value);
            expiresAt.put(key, now + ttlMs);
            return true;
        }

        /** Lua：if get(key) == expected then del(key) end（比较与删除原子）。 */
        boolean deleteIfMatch(String key, String expected, long now) {
            if (expected == null) return false;
            if (!expected.equals(get(key, now))) return false;
            values.remove(key);
            expiresAt.remove(key);
            return true;
        }

        /** Lua 续期：if get(key) == expected then pexpire(key, ttl) end。 */
        boolean renewIfMatch(String key, String expected, long ttlMs, long now) {
            if (!expected.equals(get(key, now))) return false;
            expiresAt.put(key, now + ttlMs);
            return true;
        }
    }

    /** 锁客户端：持有 owner token（UUID），释放必须校验 token。 */
    static final class RedisLock {
        final FakeRedis redis;
        final long ttlMs;
        String heldKey;
        String token;

        RedisLock(FakeRedis redis, long ttlMs) {
            this.redis = redis;
            this.ttlMs = ttlMs;
        }

        boolean tryLock(String key, long now) {
            String candidate = UUID.randomUUID().toString();
            if (redis.setNx(key, candidate, ttlMs, now)) {
                heldKey = key;
                token = candidate;
                return true;
            }
            return false;
        }

        /** 释放：只有持有者 token 匹配才删除（避免误删别人的锁）。 */
        boolean unlock(long now) {
            if (heldKey == null) return false;
            boolean removed = redis.deleteIfMatch(heldKey, token, now);
            if (removed) { heldKey = null; token = null; }
            return removed;
        }

        boolean renew(long now) {
            if (heldKey == null) return false;
            return redis.renewIfMatch(heldKey, token, ttlMs, now);
        }
    }

    /** fencing token：下游只接受更大的 token，拒绝过期持有者的写入。 */
    static final class FencedStore {
        long lastToken;
        final Map<String, String> data = new HashMap<>();

        boolean write(long fencingToken, String key, String value) {
            if (fencingToken <= lastToken) return false; // 旧持有者被拒绝
            lastToken = fencingToken;
            data.put(key, value);
            return true;
        }
    }

    public static void main(String[] args) {
        FakeRedis redis = new FakeRedis();
        RedisLock lockA = new RedisLock(redis, 30_000);

        // 1) 互斥：A 拿到锁后 B 拿不到
        check(lockA.tryLock("order:1", 0), "A 应拿到锁");
        RedisLock lockB = new RedisLock(redis, 30_000);
        check(!lockB.tryLock("order:1", 0), "B 不应拿到已被占用的锁");

        // 2) 释放必须匹配 token：B 不能释放 A 的锁
        check(!redis.deleteIfMatch("order:1", "not-a-token", 0), "错误 token 不应删锁");
        check(lockA.unlock(0), "A 应能释放自己的锁");
        check(lockB.tryLock("order:1", 0), "释放后 B 应能拿到");

        // 3) 锁过期：持有者超时未完成任务，锁自动过期后 C 可获取
        RedisLock lockC = new RedisLock(redis, 30_000);
        check(!redis.setNx("order:1", "C", 30_000, 10_000), "锁未过期不可获取");
        check(redis.setNx("order:1", "C", 30_000, 30_000), "过期后应可获取");
        redis.values.clear(); redis.expiresAt.clear();

        // 4) 租期续期：持有者定期续期避免锁过期
        RedisLock lockD = new RedisLock(redis, 10_000);
        check(lockD.tryLock("order:2", 0), "D 拿到锁");
        check(lockD.renew(5_000), "续期应成功");
        check(redis.get("order:2", 14_000) != null, "续期后应仍存在");
        check(redis.get("order:2", 11_000) != null, "续期后过期时间应延长");
        check(lockD.unlock(14_000), "续期后释放应成功");

        // 5) 业务执行超过租期：锁过期后被他人获取，原持有者写入被 fencing token 拒绝
        FencedStore store = new FencedStore();
        RedisLock oldHolder = new RedisLock(redis, 10_000);
        check(oldHolder.tryLock("job:1", 0), "旧持有者拿到锁");
        // 旧持有者拿到 fencing token = 1（用锁的获取顺序模拟）
        long token1 = 1;
        // 锁过期，新持有者拿到锁并递增 fencing token
        RedisLock newHolder = new RedisLock(redis, 10_000);
        check(newHolder.tryLock("job:1", 11_000), "锁过期后新持有者拿到");
        long token2 = 2;
        // 新持有者先写
        check(store.write(token2, "job", "new-holder"), "新持有者写入应成功");
        // 旧持有者恢复后晚到的写入应被拒绝
        check(!store.write(token1, "job", "old-holder-late"), "旧 token 写入应被拒绝");
        check(store.data.get("job").equals("new-holder"), "数据应保持新持有者的值");

        // 6) 解锁误删防护：锁过期后被 B 拿到，A 释放时 token 不匹配不会删 B 的锁
        redis.values.clear(); redis.expiresAt.clear();
        RedisLock a = new RedisLock(redis, 10_000);
        check(a.tryLock("k", 0), "A 拿到");
        RedisLock b = new RedisLock(redis, 10_000);
        check(b.tryLock("k", 10_000), "B 在 A 过期后拿到");
        check(!a.unlock(10_001), "A 释放时 token 不匹配应失败");
        check(redis.get("k", 10_001) != null, "B 的锁不应被 A 误删");
        check(b.unlock(10_001), "B 应能释放");

        // 7) Redlock 讨论：单点 Redis 主从切换可能丢锁，需要多节点多数派或 fencing
        String[] caveats = {
                "单实例 Redis 主从异步复制：主宕机可能丢锁（B 同时拿到）",
                "GC 停顿/网络延迟导致锁过期而业务未完成（需 fencing token）",
                "Redlock 时钟漂移/网络分区有争议，不保证绝对互斥"
        };
        check(caveats.length == 3, "Redlock 风险清单");

        System.out.println("PASS DistributedLockDemo: mutual exclusion, token release, lease expiry, renew, fencing, mis-delete guard");
    }
}