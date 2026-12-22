import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class DistributedIdDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /**
     * 雪花算法：时间戳（41 位）+ 数据中心（5 位）+ 机器（5 位）+ 序列（12 位）。
     * 时钟回拨时：小幅回拨等待追平，大幅回拨报错（不生成重复 ID）。
     */
    static final class Snowflake {
        static final long EPOCH = 1_700_000_000_000L; // 自定义起点
        final long workerId;
        final long datacenterId;
        long lastTimestamp = -1L;
        long sequence = 0;
        long lastGeneratedId;
        int clockBackwards;

        Snowflake(long datacenterId, long workerId) {
            if (datacenterId < 0 || datacenterId > 31) throw new IllegalArgumentException("datacenterId 0..31");
            if (workerId < 0 || workerId > 31) throw new IllegalArgumentException("workerId 0..31");
            this.datacenterId = datacenterId;
            this.workerId = workerId;
        }

        synchronized long nextId(long now) {
            if (now < lastTimestamp) {
                clockBackwards++;
                long diff = lastTimestamp - now;
                if (diff > 5) throw new IllegalStateException("时钟回拨过大: " + diff + "ms");
                while (now < lastTimestamp) now++; // 小幅回拨：等待追平（有界）
            }
            if (now == lastTimestamp) {
                sequence = (sequence + 1) & 0xFFF;
                if (sequence == 0) {
                    while (now <= lastTimestamp) now++; // 序列用尽，等下一毫秒
                }
            } else {
                sequence = 0;
            }
            lastTimestamp = now;
            long id = ((now - EPOCH) << 22)
                    | (datacenterId << 17)
                    | (workerId << 12)
                    | sequence;
            lastGeneratedId = id;
            return id;
        }

        long lastTimestamp() { return lastTimestamp; }
        long sequence() { return sequence; }
    }

    /** 号段模式：从数据库/Redis 一次取一段（如 1000 个），本地发号，用尽再取。 */
    static final class SegmentAllocator {
        static final int STEP = 1000;
        long current;
        long max;
        int allocs;

        long nextId() {
            if (current >= max) allocate();
            return ++current;
        }

        void allocate() {
            current = max;
            max = max + STEP;
            allocs++;
        }
    }

    /** Redis INCR：单调递增，但需要持久化与过期控制。 */
    static final class RedisCounter {
        long value;
        long incr() { return ++value; }
    }

    public static void main(String[] args) {
        // 1) 雪花 ID 结构与唯一性
        Snowflake snow = new Snowflake(3, 7);
        long base = 1_700_000_000_000L;
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 1000; i++) ids.add(snow.nextId(base + i / 100));
        check(ids.size() == 1000, "1000 个 ID 应唯一: " + ids.size());
        long first = snow.nextId(base + 100);
        check(first > 0, "ID 应为正数");

        // 2) 解码验证：能还原出时间戳/数据中心/机器/序列
        long decodedWorker = (first >> 12) & 31;
        long decodedDatacenter = (first >> 17) & 31;
        long decodedTs = (first >> 22) + Snowflake.EPOCH;
        check(decodedWorker == 7 && decodedDatacenter == 3, "worker/datacenter 解码错误");
        check(decodedTs == base + 100, "时间戳解码错误: " + decodedTs);

        // 3) 同毫秒序列递增
        Snowflake sameMs = new Snowflake(0, 0);
        long t0 = base;
        long a = sameMs.nextId(t0);
        long b = sameMs.nextId(t0);
        long c = sameMs.nextId(t0);
        check(a < b && b < c, "同毫秒应递增");
        check(sameMs.sequence() == 2, "序列应为 2: " + sameMs.sequence());

        // 4) 时钟回拨：小幅回拨（<=5ms）等待追平，不重复
        Snowflake backwards = new Snowflake(0, 0);
        long x = backwards.nextId(base + 10);
        long y = backwards.nextId(base + 8); // 回拨 2ms：等待追平到 base+10
        check(backwards.clockBackwards == 1, "应检测到一次回拨");
        check(y > x, "小幅回拨后应仍生成更大 ID: " + x + " -> " + y);
        check(backwards.lastTimestamp() == base + 10, "应等待到上次时间戳");

        // 5) 时钟回拨过大（>5ms）：报错拒绝
        Snowflake bigBackwards = new Snowflake(0, 0);
        bigBackwards.nextId(base + 100);
        boolean rejected = false;
        try { bigBackwards.nextId(base + 90); } catch (IllegalStateException e) { rejected = true; }
        check(rejected, "大幅回拨应拒绝生成");

        // 6) 不同 worker 的 ID 不冲突
        Snowflake w1 = new Snowflake(1, 1);
        Snowflake w2 = new Snowflake(1, 2);
        check(w1.nextId(base) != w2.nextId(base), "不同 worker 同毫秒同序列也应不同");

        // 7) 号段模式：1000 一批，2500 个 ID 需要 3 次分配
        SegmentAllocator segment = new SegmentAllocator();
        Set<Long> segmentIds = new HashSet<>();
        for (int i = 0; i < 2500; i++) segmentIds.add(segment.nextId());
        check(segmentIds.size() == 2500, "号段 ID 应唯一");
        check(segment.allocs == 3, "应分配 3 次: " + segment.allocs);

        // 8) Redis INCR：单调递增
        RedisCounter counter = new RedisCounter();
        check(counter.incr() == 1 && counter.incr() == 2 && counter.incr() == 3, "INCR 递增错误");

        // 9) 全局唯一 ID 选型对比要点
        Map<String, String> tradeoffs = new HashMap<>();
        tradeoffs.put("UUID", "本地生成无网络；无序、占空间、索引不友好");
        tradeoffs.put("Snowflake", "趋势递增有信息；依赖时钟、需 workerId 分配");
        tradeoffs.put("Segment", "数据库持久化可控；号段用尽需取号、可能浪费");
        tradeoffs.put("Redis INCR", "简单单调；依赖 Redis 持久化与主从");
        check(tradeoffs.size() == 4, "选型维度");

        System.out.println("PASS DistributedIdDemo: snowflake decode, sequence, small/large clock rollback, worker isolation, segment, INCR");
    }
}