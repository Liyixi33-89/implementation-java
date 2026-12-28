package cfg;

import cfg.ConfigModels.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * 配置客户端：本地缓存（key → 值 + 版本）、按版本增量拉取、订阅变更回调。
 * 拉取失败时保留旧缓存（stale 可读），不能因为配置中心不可用而让业务无配置可用。
 *
 * 并发（审查修复 CFG-006）：缓存/订阅集合/追踪列表全部线程安全数据结构 + 刷新串行化，
 * 避免并发 refresh/subscribe/get 时 LinkedHashMap 结构损坏或订阅回调丢失。
 */
public final class ConfigClient {
    private final ConfigStore store;
    private final Map<String, CachedValue> cache = new ConcurrentHashMap<>();
    private final Map<String, List<BiConsumer<String, CachedValue>>> listeners = new ConcurrentHashMap<>();
    private final List<String> trace = new CopyOnWriteArrayList<>();
    private final Object refreshLock = new Object();
    private volatile long lastSyncVersion;

    public record CachedValue(String value, long version) {}

    public ConfigClient(ConfigStore store) { this.store = store; }

    /** 拉取/刷新指定 key；仅当版本变化时更新缓存并触发订阅回调。 */
    public CachedValue refresh(String key) {
        synchronized (refreshLock) { // 刷新串行化：避免并发刷新重复回调/乱序覆盖
            ConfigVersion latest = store.latest(key);
            CachedValue previous = cache.get(key);
            CachedValue next = new CachedValue(latest.value(), latest.version());
            if (previous == null || previous.version() != next.version()) {
                cache.put(key, next);
                trace.add("update " + key + " v" + next.version());
                for (BiConsumer<String, CachedValue> listener : listeners.getOrDefault(key, List.of())) {
                    listener.accept(key, next);
                }
            }
            // 同步进度：记录本次拉取到的最高版本（单调不回退）
            if (next.version() > lastSyncVersion) lastSyncVersion = next.version();
            return next;
        }
    }

    /** 读取缓存；没有缓存时返回 null（业务需有默认值兜底）。 */
    public CachedValue get(String key) { return cache.get(key); }

    /** 订阅变更（配置刷新时回调）。 */
    public void subscribe(String key, BiConsumer<String, CachedValue> listener) {
        listeners.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    /** 当前已同步到的最高版本（单调递增）。 */
    public long lastSyncVersion() { return lastSyncVersion; }

    public List<String> trace() { return new ArrayList<>(trace); }

    public static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        ConfigStore store = new ConfigStore(null);
        store.create("timeout", ConfigType.INT, "3000", "admin", 0);
        store.create("feature.x", ConfigType.BOOL, "false", "admin", 0);

        ConfigClient client = new ConfigClient(store);
        List<String> events = new ArrayList<>();
        client.subscribe("timeout", (k, v) -> events.add(k + "=" + v.value() + "@" + v.version()));

        // 1) 首次拉取
        CachedValue first = client.refresh("timeout");
        check(first.value().equals("3000") && first.version() == 0, "首次拉取应为 v0");
        check(events.size() == 1, "订阅应触发 1 次");

        // 2) 无变化刷新不触发回调
        client.refresh("timeout");
        check(events.size() == 1, "版本未变不应触发回调");

        // 3) 发布新版本后刷新只触发一次；lastSyncVersion 同步推进
        store.publish("timeout", 0, "admin", "5000", "raise", 10);
        CachedValue second = client.refresh("timeout");
        check(second.value().equals("5000") && second.version() == 1, "应拉到 v1=5000");
        check(events.size() == 2 && events.get(1).equals("timeout=5000@1"), "变更回调内容: " + events);
        check(client.lastSyncVersion() == 1, "lastSyncVersion 应推进到 1: " + client.lastSyncVersion());

        // 4) 回滚为发布新版本 v2
        store.rollback("timeout", 1, 0, "admin", "rollback to initial", 20);
        CachedValue third = client.refresh("timeout");
        check(third.value().equals("3000") && third.version() == 2, "回滚应产生 v2=3000: " + third);
        check(client.lastSyncVersion() == 2, "lastSyncVersion 应推进到 2: " + client.lastSyncVersion());
        check(store.audits("timeout").size() >= 3, "审计应记录创建/发布/回滚");

        // 5) 未知 key：抛出明确异常（客户端可捕获并保留旧缓存）
        boolean notFound = false;
        try { client.refresh("missing.key"); } catch (ConfigNotFoundException e) { notFound = true; }
        check(notFound, "未知 key 应抛 ConfigNotFoundException");
        check(client.get("timeout").value().equals("3000"), "失败后旧缓存应保留可读");

        System.out.println("PASS cfg.ConfigClient: cache, version diff, subscriber, rollback as new version, stale fallback, sync version");
    }
}
