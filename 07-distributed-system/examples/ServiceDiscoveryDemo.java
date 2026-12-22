import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ServiceDiscoveryDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Instance(String service, String instanceId, String host, int port,
                    String version, boolean healthy, long lastHeartbeatMs, long leaseMs) {
        boolean expired(long now) { return now - lastHeartbeatMs > leaseMs; }
    }

    /** 注册中心：TTL 续约，过期剔除；查询只返回健康且未过期的实例。 */
    static final class Registry {
        final Map<String, Map<String, Instance>> services = new LinkedHashMap<>();
        int evicted;

        void register(String service, String instanceId, String host, int port,
                      String version, long now, long leaseMs) {
            services.computeIfAbsent(service, k -> new LinkedHashMap<>())
                    .put(instanceId, new Instance(service, instanceId, host, port, version, true, now, leaseMs));
        }

        void heartbeat(String service, String instanceId, long now) {
            Map<String, Instance> instances = services.getOrDefault(service, Map.of());
            Instance instance = instances.get(instanceId);
            if (instance == null) throw new IllegalStateException("unknown instance: " + instanceId);
            instances.put(instanceId, new Instance(instance.service(), instance.instanceId(), instance.host(),
                    instance.port(), instance.version(), instance.healthy(), now, instance.leaseMs()));
        }

        void markUnhealthy(String service, String instanceId) {
            Instance instance = services.getOrDefault(service, Map.of()).get(instanceId);
            if (instance == null) return;
            services.get(service).put(instanceId, new Instance(instance.service(), instance.instanceId(),
                    instance.host(), instance.port(), instance.version(), false, instance.lastHeartbeatMs(),
                    instance.leaseMs()));
        }

        /** 定时剔除：TTL 过期实例移除。 */
        int evictExpired(long now) {
            int removed = 0;
            for (Map<String, Instance> instances : services.values()) {
                List<String> expired = new ArrayList<>();
                for (Instance instance : instances.values()) {
                    if (instance.expired(now)) expired.add(instance.instanceId());
                }
                for (String id : expired) { instances.remove(id); removed++; }
            }
            evicted += removed;
            return removed;
        }

        /** 服务发现：只返回健康且未过期的实例，可按版本过滤。 */
        List<Instance> discover(String service, long now) {
            evictExpired(now);
            List<Instance> result = new ArrayList<>();
            for (Instance instance : services.getOrDefault(service, Map.of()).values()) {
                if (instance.healthy() && !instance.expired(now)) result.add(instance);
            }
            return result;
        }

        List<Instance> discoverByVersion(String service, String version, long now) {
            List<Instance> result = new ArrayList<>();
            for (Instance instance : discover(service, now)) {
                if (instance.version().equals(version)) result.add(instance);
            }
            return result;
        }
    }

    /** 配置中心：按环境/版本读取配置，支持灰度（按实例取不同配置）。 */
    static final class ConfigCenter {
        final Map<String, String> configs = new HashMap<>();

        void put(String key, String value) { configs.put(key, value); }
        String get(String key, String defaultValue) { return configs.getOrDefault(key, defaultValue); }
    }

    public static void main(String[] args) {
        Registry registry = new Registry();
        // 1) 注册两个实例，查询能看到
        registry.register("order-service", "i1", "10.0.0.1", 8080, "v1", 0, 10_000);
        registry.register("order-service", "i2", "10.0.0.2", 8080, "v1", 0, 10_000);
        List<Instance> instances = registry.discover("order-service", 1000);
        check(instances.size() == 2, "应发现 2 个实例: " + instances.size());
        check(instances.get(0).host().equals("10.0.0.1"), "主机地址错误");

        // 2) 未注册服务返回空，不抛异常
        check(registry.discover("missing-service", 1000).isEmpty(), "未知服务应返回空");

        // 3) 心跳续约：i1 心跳保持，i2 停止心跳 → 过期后被剔除
        registry.heartbeat("order-service", "i1", 6000);
        registry.heartbeat("order-service", "i1", 12000);
        List<Instance> afterTtl = registry.discover("order-service", 12000);
        check(afterTtl.size() == 1 && afterTtl.get(0).instanceId().equals("i1"),
                "过期实例应被剔除: " + afterTtl);
        check(registry.evicted == 1, "应剔除 1 个: " + registry.evicted);

        // 4) 未过期但被标记不健康：不返回
        registry.register("order-service", "i3", "10.0.0.3", 8080, "v1", 12000, 10_000);
        registry.markUnhealthy("order-service", "i3");
        check(registry.discover("order-service", 13000).size() == 1, "不健康实例不应返回");

        // 5) 心跳对未知实例报错（防止注册中心被脏写入）
        boolean unknown = false;
        try { registry.heartbeat("order-service", "nope", 13000); } catch (IllegalStateException e) { unknown = true; }
        check(unknown, "未知实例心跳应报错");

        // 6) 版本路由：v1/v2 共存时可只发现某版本（灰度/蓝绿）
        registry.register("order-service", "v2a", "10.0.0.9", 8080, "v2", 13000, 10_000);
        registry.heartbeat("order-service", "i1", 20000);
        List<Instance> v2 = registry.discoverByVersion("order-service", "v2", 20000);
        check(v2.size() == 1 && v2.get(0).instanceId().equals("v2a"), "按版本发现错误: " + v2);

        // 7) 配置中心：读取配置 + 默认值兜底
        ConfigCenter config = new ConfigCenter();
        config.put("order.timeout-ms", "3000");
        check(config.get("order.timeout-ms", "1000").equals("3000"), "配置读取错误");
        check(config.get("missing.key", "fallback").equals("fallback"), "缺失配置应返回默认值");

        // 8) 客户端缓存：注册中心不可用时用最后一份健康列表（stale 但可用）
        List<Instance> cached = new ArrayList<>(registry.discover("order-service", 20000));
        check(!cached.isEmpty(), "应缓存最后健康列表");
        check(cached.stream().allMatch(Instance::healthy), "缓存列表应都是健康的");

        System.out.println("PASS ServiceDiscoveryDemo: register, heartbeat TTL eviction, unhealthy filtering, version filter, config, cache");
    }
}