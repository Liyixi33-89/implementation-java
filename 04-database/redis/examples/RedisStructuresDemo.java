import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RedisStructuresDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** String：值 + 过期时间；过期删除分惰性删除与定期抽样。 */
    static final class StringStore {
        final Map<String, String> values = new HashMap<>();
        final Map<String, Long> expiresAt = new HashMap<>();
        int lazyDeletes;

        void set(String key, String value) { values.put(key, value); expiresAt.remove(key); }

        void setex(String key, String value, long now, long ttlSeconds) {
            values.put(key, value);
            expiresAt.put(key, now + ttlSeconds);
        }

        String get(String key, long now) {
            Long at = expiresAt.get(key);
            if (at != null && at <= now) {
                values.remove(key);
                expiresAt.remove(key);
                lazyDeletes++; // 惰性删除：只在访问时发现过期
                return null;
            }
            return values.get(key);
        }

        long incr(String key) {
            long next = Long.parseLong(values.getOrDefault(key, "0")) + 1;
            values.put(key, Long.toString(next));
            return next;
        }

        int sweep(long now, int sample) {
            int removed = 0;
            List<String> keys = new ArrayList<>(expiresAt.keySet());
            for (int i = 0; i < Math.min(sample, keys.size()); i++) {
                String key = keys.get(i);
                Long at = expiresAt.get(key);
                if (at != null && at <= now) {
                    values.remove(key);
                    expiresAt.remove(key);
                    removed++;
                }
            }
            return removed;
        }
    }

    /** Hash：字段级更新；小 Hash 用 listpack，字段数超过阈值转 hashtable。 */
    static final class HashValue {
        static final int LISTPACK_MAX = 512;
        final Map<String, String> fields = new LinkedHashMap<>();
        boolean hashtable;

        void hset(String field, String value) {
            fields.put(field, value);
            if (fields.size() > LISTPACK_MAX) hashtable = true;
        }

        String hget(String field) { return fields.get(field); }
        int hlen() { return fields.size(); }
    }

    /** List：双向链表 / quicklist，两侧插入、按区间读取。 */
    static final class ListValue {
        final Deque<String> items = new java.util.ArrayDeque<>();
        void lpush(String v) { items.addFirst(v); }
        void rpush(String v) { items.addLast(v); }
        String rpop() { return items.pollLast(); }
        List<String> lrange(int start, int endExclusive) {
            List<String> all = new ArrayList<>(items);
            return all.subList(Math.min(start, all.size()), Math.min(endExclusive, all.size()));
        }
    }

    /** ZSet：按 score 有序；score 相同按成员字典序；小集合用 listpack，大集合用 skiplist。 */
    static final class ZSetValue {
        final Map<String, Double> scores = new LinkedHashMap<>();
        void zadd(String member, double score) { scores.put(member, score); }
        List<String> zrange() {
            return scores.entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .map(Map.Entry::getKey).toList();
        }
        int zrank(String member) {
            List<String> ordered = zrange();
            return ordered.indexOf(member);
        }
    }

    /** Bitmap：用位存签到，BITCOUNT 统计 1 的个数。 */
    static final class Bitmap {
        long bits;
        void setbit(int offset, boolean value) {
            if (value) bits |= (1L << offset);
            else bits &= ~(1L << offset);
        }
        int bitcount() { return Long.bitCount(bits); }
    }

    /** HyperLogLog：14 位桶、6 位寄存器，用线性计数估计较小基数（误差约几个百分点）。 */
    static final class HyperLogLog {
        static final int M = 1 << 14;
        final byte[] registers = new byte[M];

        static long hash64(String s) {
            long h = 0xcbf29ce484222325L;
            for (int i = 0; i < s.length(); i++) {
                h ^= s.charAt(i);
                h *= 0x100000001b3L;
            }
            h ^= h >>> 33;
            h *= 0xff51afd7ed558ccdL;
            h ^= h >>> 33;
            return h;
        }

        void pfadd(String value) {
            long h = hash64(value);
            int index = (int) (h >>> 50);
            long rest = h & ((1L << 50) - 1);
            int rho = rest == 0 ? 51 : Long.numberOfLeadingZeros(rest) - 13;
            if (rho > registers[index]) registers[index] = (byte) rho;
        }

        long pfcount() {
            double sum = 0;
            int zeros = 0;
            for (byte r : registers) {
                if (r == 0) zeros++;
                sum += Math.pow(2, -r);
            }
            double raw = 0.7213 / (1 + 1.079 / M) * M * M / sum;
            if (raw <= 2.5 * M && zeros > 0) return Math.round(M * Math.log((double) M / zeros));
            return Math.round(raw);
        }
    }

    /** GEO：底层是 ZSet（score 为 geohash），查询按距离过滤。 */
    static final class GeoValue {
        record Place(String name, double lat, double lon) {}
        final Map<String, double[]> coords = new LinkedHashMap<>();
        void geoadd(String name, double lat, double lon) { coords.put(name, new double[]{lat, lon}); }
        List<String> geosearch(double lat, double lon, double radiusKm) {
            List<String> result = new ArrayList<>();
            coords.entrySet().stream()
                    .filter(e -> haversine(lat, lon, e.getValue()[0], e.getValue()[1]) <= radiusKm)
                    .sorted(Comparator.comparingDouble(e -> haversine(lat, lon, e.getValue()[0], e.getValue()[1])))
                    .forEach(e -> result.add(e.getKey()));
            return result;
        }
        static double haversine(double lat1, double lon1, double lat2, double lon2) {
            double r = 6371.0;
            double dLat = Math.toRadians(lat2 - lat1);
            double dLon = Math.toRadians(lon2 - lon1);
            double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                    + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                    * Math.sin(dLon / 2) * Math.sin(dLon / 2);
            return 2 * r * Math.asin(Math.sqrt(a));
        }
    }

    public static void main(String[] args) {
        // String + TTL：惰性删除与定期抽样
        StringStore strings = new StringStore();
        strings.set("k", "v");
        check("v".equals(strings.get("k", 0)), "String 读写错误");
        strings.setex("temp", "x", 100, 5);
        check("x".equals(strings.get("temp", 104)), "TTL 未到期应存在");
        check(strings.get("temp", 105) == null && strings.lazyDeletes == 1, "过期后应惰性删除");
        check(strings.incr("counter") == 1 && strings.incr("counter") == 2, "INCR 错误");
        strings.setex("a", "1", 0, 1);
        strings.setex("b", "2", 0, 1);
        check(strings.sweep(2, 10) == 2, "定期抽样应清理过期键");

        // Hash：字段级更新与编码阈值
        HashValue hash = new HashValue();
        hash.hset("name", "alice");
        hash.hset("age", "20");
        hash.hset("age", "21");
        check(hash.hlen() == 2 && "21".equals(hash.hget("age")), "Hash 字段更新错误");
        for (int i = 0; i < 512; i++) hash.hset("f" + i, "v");
        check(hash.hashtable, "字段数超过 512 应转为 hashtable");

        // List：两侧插入与范围读取
        ListValue list = new ListValue();
        list.lpush("b");
        list.lpush("a");
        list.rpush("c");
        check(list.lrange(0, 3).equals(List.of("a", "b", "c")), "List 顺序错误");
        check("c".equals(list.rpop()) && list.items.size() == 2, "List 弹出错误");

        // Set：去重与交集
        Set<String> setA = new HashSet<>(Set.of("a", "b", "c"));
        Set<String> setB = new HashSet<>(Set.of("b", "c", "d"));
        Set<String> inter = new HashSet<>(setA);
        inter.retainAll(setB);
        check(inter.equals(Set.of("b", "c")), "Set 交集错误");

        // ZSet：按 score 排序，同分按字典序
        ZSetValue zset = new ZSetValue();
        zset.zadd("b", 10);
        zset.zadd("a", 10);
        zset.zadd("c", 5);
        check(zset.zrange().equals(List.of("c", "a", "b")), "ZSet 排序错误: " + zset.zrange());
        check(zset.zrank("a") == 1, "ZSet 排名错误");

        // Bitmap：签到
        Bitmap bitmap = new Bitmap();
        bitmap.setbit(0, true);
        bitmap.setbit(1, true);
        bitmap.setbit(2, false);
        bitmap.setbit(3, true);
        check(bitmap.bitcount() == 3, "Bitmap 计数错误");

        // HyperLogLog：UV 近似统计
        HyperLogLog hll = new HyperLogLog();
        for (int i = 0; i < 10_000; i++) hll.pfadd("user-" + i);
        long estimate = hll.pfcount();
        check(Math.abs(estimate - 10_000) < 1_500, "HLL 估计误差过大: " + estimate);

        // GEO：附近的人
        GeoValue geo = new GeoValue();
        geo.geoadd("beijing", 39.9042, 116.4074);
        geo.geoadd("tianjin", 39.0842, 117.2009);
        geo.geoadd("shanghai", 31.2304, 121.4737);
        List<String> near = geo.geosearch(39.9042, 116.4074, 200);
        check(near.equals(List.of("beijing", "tianjin")), "GEO 附近查询错误: " + near);

        System.out.println("PASS RedisStructuresDemo: string/TTL, hash encoding, list, set, zset, bitmap, HLL, geo");
    }
}