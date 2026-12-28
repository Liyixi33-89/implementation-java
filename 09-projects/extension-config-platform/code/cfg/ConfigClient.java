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
    /** 每个 key 各自独立的同步版本（不同 key 的版本号是各自独立的，不能混成一个全局游标）。 */
    private final Map<String, Long> lastSyncVersions = new ConcurrentHashMap<>();
    /** 回调异常次数（诊断用）：单个 listener 抛异常不影响其他订阅者。 */
    private final java.util.concurrent.atomic.AtomicInteger listenerFailures =
            new java.util.concurrent.atomic.AtomicInteger();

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
                    try {
                        listener.accept(key, next);
                    } catch (RuntimeException e) {
                        // 单订阅者异常不得影响其他订阅者（缓存已更新，后续 refresh 不会再触发它）
                        listenerFailures.incrementAndGet();
                        System.out.println("WARN ConfigClient listener failed for " + key + ": " + e);
                    }
                }
            }
            // 同步进度：按 key 记录本次拉取到的版本（不同 key 版本号独立，不能混成全局游标）
            lastSyncVersions.merge(key, next.version(), Math::max);
            return next;
        }
    }

    /** 读取缓存；没有缓存时返回 null（业务需有默认值兜底）。 */
    public CachedValue get(String key) { return cache.get(key); }

    /** 订阅变更（配置刷新时回调）。 */
    public void subscribe(String key, BiConsumer<String, CachedValue> listener) {
        listeners.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    /** 指定 key 已同步到的最高版本（每个 key 独立，单调不回退；未同步返回 0）。 */
    public long lastSyncVersion(String key) {
        Long v = lastSyncVersions.get(key);
        return v == null ? 0L : v;
    }

    /** 所有 key 的同步版本快照（key → 已同步版本）。 */
    public Map<String, Long> lastSyncVersions() { return Map.copyOf(lastSyncVersions); }

    /** 回调异常次数（诊断用）。 */
    public int listenerFailures() { return listenerFailures.get(); }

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

        // 3) 发布新版本后刷新只触发一次；lastSyncVersion（按 key）同步推进
        store.publish("timeout", 0, "admin", "5000", "raise", 10);
        CachedValue second = client.refresh("timeout");
        check(second.value().equals("5000") && second.version() == 1, "应拉到 v1=5000");
        check(events.size() == 2 && events.get(1).equals("timeout=5000@1"), "变更回调内容: " + events);
        check(client.lastSyncVersion("timeout") == 1, "timeout 的 lastSyncVersion 应为 1: " + client.lastSyncVersion("timeout"));

        // 4) 回滚为发布新版本 v2
        store.rollback("timeout", 1, 0, "admin", "rollback to initial", 20);
        CachedValue third = client.refresh("timeout");
        check(third.value().equals("3000") && third.version() == 2, "回滚应产生 v2=3000: " + third);
        check(client.lastSyncVersion("timeout") == 2, "timeout 的 lastSyncVersion 应为 2: " + client.lastSyncVersion("timeout"));
        check(client.lastSyncVersion("feature.x") == 0, "未刷新的 key 不应受影响: " + client.lastSyncVersion("feature.x"));
        check(store.audits("timeout").size() >= 3, "审计应记录创建/发布/回滚");

        // 5) 未知 key：抛出明确异常（客户端可捕获并保留旧缓存）
        boolean notFound = false;
        try { client.refresh("missing.key"); } catch (ConfigNotFoundException e) { notFound = true; }
        check(notFound, "未知 key 应抛 ConfigNotFoundException");
        check(client.get("timeout").value().equals("3000"), "失败后旧缓存应保留可读");

        System.out.println("PASS cfg.ConfigClient: cache, version diff, subscriber, rollback as new version, stale fallback, sync version");
    }
}
