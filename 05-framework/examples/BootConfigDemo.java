import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BootConfigDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟自动配置类：带条件，满足才注册。 */
    record AutoConfig(String name, String conditionOnClass, String conditionOnProperty,
                      boolean onMissingBean, java.util.function.Supplier<Object> bean) {}

    /** 模拟条件评估：检查类是否存在、属性是否存在/取值是否匹配。 */
    static final class ConditionEvaluator {
        final Map<String, String> properties;
        final List<String> availableBeans = new ArrayList<>();

        ConditionEvaluator(Map<String, String> properties) { this.properties = properties; }

        boolean matches(AutoConfig config) {
            if (config.conditionOnClass() != null) {
                try { Class.forName(config.conditionOnClass()); }
                catch (ClassNotFoundException notFound) { return false; }
            }
            if (config.conditionOnProperty() != null) {
                String[] parts = config.conditionOnProperty().split("=", 2);
                String actual = properties.get(parts[0]);
                if (actual == null) return false;
                if (parts.length == 2 && !parts[1].equals(actual)) return false;
            }
            if (config.onMissingBean() && availableBeans.contains(config.name())) return false;
            return true;
        }

        boolean evaluate(List<AutoConfig> configs) {
            boolean any = false;
            for (AutoConfig config : configs) {
                if (matches(config)) {
                    availableBeans.add(config.name());
                    any = true;
                }
            }
            return any;
        }
    }

    /** 模拟 Starter 自动配置导入：只有引入了对应依赖类才会生效。 */
    static final class AutoConfigurationImportSelector {
        static List<String> selectImports(boolean hasDependencyClass) {
            List<String> imports = new ArrayList<>();
            if (hasDependencyClass) imports.add("DataSourceAutoConfiguration");
            imports.add("WebMvcAutoConfiguration");
            return imports;
        }
    }

    public static void main(String[] args) {
        // 1) 条件装配：有属性且类存在才生效
        Map<String, String> props = new LinkedHashMap<>();
        props.put("app.cache.enabled", "true");
        props.put("app.mq.type", "rocketmq");
        ConditionEvaluator evaluator = new ConditionEvaluator(props);
        AutoConfig cacheConfig = new AutoConfig("cacheManager", null, "app.cache.enabled=true",
                true, () -> "CacheManager");
        AutoConfig mqConfig = new AutoConfig("mqProducer", null, "app.mq.type=rocketmq",
                true, () -> "RocketMqProducer");
        AutoConfig missingClass = new AutoConfig("redisTemplate", "com.example.NotExists",
                null, true, () -> "RedisTemplate");

        check(evaluator.matches(cacheConfig), "属性满足应生效");
        check(evaluator.matches(mqConfig), "mq.type=rocketmq 应生效");
        check(!evaluator.matches(missingClass), "类不存在应不生效");

        // 2) @ConditionalOnMissingBean：已存在自定义 Bean 时不覆盖
        evaluator.availableBeans.clear();
        evaluator.availableBeans.add("cacheManager"); // 用户自定义了
        check(!evaluator.matches(cacheConfig), "已有自定义 Bean 时自动配置不生效");
        evaluator.availableBeans.clear();
        check(evaluator.matches(cacheConfig), "没有自定义 Bean 时自动配置生效");

        // 3) 属性值不匹配：条件不满足
        props.put("app.mq.type", "rabbitmq");
        ConditionEvaluator rabbit = new ConditionEvaluator(props);
        check(!rabbit.matches(mqConfig), "属性值不匹配应不生效");
        check(props.get("app.mq.type").equals("rabbitmq"), "属性读取正确");

        // 4) 自动配置导入选择：有依赖才有 DataSource 自动配置
        List<String> withoutDependency = AutoConfigurationImportSelector.selectImports(false);
        check(withoutDependency.equals(List.of("WebMvcAutoConfiguration")),
                "没引入依赖时不应导入 DataSource 自动配置: " + withoutDependency);
        List<String> withDependency = AutoConfigurationImportSelector.selectImports(true);
        check(withDependency.contains("DataSourceAutoConfiguration"), "引入依赖后应导入");
        check(withDependency.size() == 2, "应导入两个自动配置");

        // 5) Profile：dev/prod 不同配置覆盖
        Map<String, String> base = new LinkedHashMap<>();
        base.put("db.url", "jdbc:mysql://localhost:3306/dev");
        base.put("log.level", "DEBUG");
        Map<String, String> prod = new LinkedHashMap<>(base);
        prod.put("db.url", "jdbc:mysql://prod:3306/app");
        prod.put("log.level", "INFO");
        check(prod.get("db.url").contains("prod"), "profile 覆盖应生效");
        check(prod.get("log.level").equals("INFO"), "profile 应覆盖日志级别");

        // 6) 自定义 Starter：导入列表 + 条件 + 绑定配置属性
        Map<String, String> starterProps = new LinkedHashMap<>();
        starterProps.put("demo.client.enabled", "true");
        starterProps.put("demo.client.timeout-ms", "3000");
        ConditionEvaluator starter = new ConditionEvaluator(starterProps);
        AutoConfig clientConfig = new AutoConfig("demoClient", null, "demo.client.enabled=true",
                true, () -> "DemoClient(timeout=" + starterProps.get("demo.client.timeout-ms") + ")");
        check(starter.matches(clientConfig), "自定义 Starter 条件应满足");
        check(clientConfig.bean().get().equals("DemoClient(timeout=3000)"), "配置属性绑定错误");

        // 7) 无条件自动配置：总是生效
        AutoConfig unconditional = new AutoConfig("clock", null, null, false, () -> "Clock");
        check(starter.matches(unconditional), "无条件配置应总是生效");

        System.out.println("PASS BootConfigDemo: conditional bean missing, property match, import selector, profile override, starter");
    }
}