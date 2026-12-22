import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SpringBeanDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface Component {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface PostConstruct {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface PreDestroy {}

    /** BeanPostProcessor 的迷你版本：在初始化前后插入处理。 */
    interface BeanPostProcessor {
        default Object beforeInit(Object bean, String name) { return bean; }
        default Object afterInit(Object bean, String name) { return bean; }
    }

    interface InitializingBean { void afterPropertiesSet(); }
    interface DisposableBean { void destroy(); }

    static final class LifecycleLog {
        final List<String> events = new ArrayList<>();
        void add(String event) { events.add(event); }
    }

    /** 迷你容器：实例化 → 属性（这里用构造器注入代替）→ BPP before → 初始化 → BPP after → 销毁。 */
    static final class MiniContainer {
        final Map<String, Class<?>> definitions = new LinkedHashMap<>();
        final Map<String, Object> singletons = new LinkedHashMap<>();
        final List<BeanPostProcessor> postProcessors = new ArrayList<>();
        final LifecycleLog log = new LifecycleLog();

        void register(Class<?> type) { definitions.put(type.getSimpleName(), type); }

        Object getBean(String name) {
            if (singletons.containsKey(name)) return singletons.get(name);
            Class<?> type = definitions.get(name);
            if (type == null) throw new IllegalStateException("no bean: " + name);
            Object instance = construct(type);
            log.add("instantiated:" + name);
            for (BeanPostProcessor bpp : postProcessors) instance = bpp.beforeInit(instance, name);
            log.add("beforeInit:" + name);
            instance = invokePostConstruct(instance, name);
            if (instance instanceof InitializingBean init) {
                init.afterPropertiesSet();
                log.add("afterPropertiesSet:" + name);
            }
            for (BeanPostProcessor bpp : postProcessors) {
                Object wrapped = bpp.afterInit(instance, name);
                if (wrapped != instance) log.add("bppAfterReplaced:" + name);
                instance = wrapped;
            }
            singletons.put(name, instance);
            return instance;
        }

        Object construct(Class<?> type) {
            try {
                Constructor<?>[] constructors = type.getDeclaredConstructors();
                if (constructors.length != 1) throw new IllegalStateException("single constructor required: " + type);
                Constructor<?> constructor = constructors[0];
                Object[] args = new Object[constructor.getParameterCount()];
                Class<?>[] parameterTypes = constructor.getParameterTypes();
                for (int i = 0; i < args.length; i++) {
                    String dependency = parameterTypes[i].getSimpleName();
                    if (definitions.containsKey(dependency)) args[i] = getBean(dependency);
                    else throw new IllegalStateException("missing dependency: " + dependency);
                }
                constructor.setAccessible(true);
                return constructor.newInstance(args);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("construct failed: " + type, failure);
            }
        }

        Object invokePostConstruct(Object instance, String name) {
            for (Method method : instance.getClass().getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PostConstruct.class)) continue;
                try {
                    method.setAccessible(true);
                    method.invoke(instance);
                    log.add("postConstruct:" + name + "." + method.getName());
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            }
            return instance;
        }

        void close() {
            for (Map.Entry<String, Object> entry : singletons.entrySet()) {
                Object bean = entry.getValue();
                if (bean instanceof DisposableBean disposable) {
                    disposable.destroy();
                    log.add("destroyed:" + entry.getKey());
                }
                for (Method method : bean.getClass().getDeclaredMethods()) {
                    if (method.isAnnotationPresent(PreDestroy.class)) {
                        try {
                            method.setAccessible(true);
                            method.invoke(bean);
                            log.add("preDestroy:" + entry.getKey() + "." + method.getName());
                        } catch (ReflectiveOperationException failure) {
                            throw new IllegalStateException(failure);
                        }
                    }
                }
            }
            singletons.clear();
        }
    }

    static final class CacheWarmup {
        boolean warmed;
        void load() { warmed = true; }
        boolean isWarmed() { return warmed; }
    }

    @Component
    static class OrderService implements InitializingBean, DisposableBean {
        final CacheWarmup warmup;
        boolean ready;
        boolean destroyed;

        OrderService(CacheWarmup warmup) { this.warmup = warmup; }

        @PostConstruct void init() { ready = true; }

        @Override public void afterPropertiesSet() { /* 初始化逻辑 */ }

        @Override public void destroy() { destroyed = true; }

        @PreDestroy void cleanup() { /* 销毁逻辑 */ }
    }

    /** 代理式后处理器：afterInit 观察 Bean 并记录日志（不改动实例，避免丢失初始化状态）。 */
    static final class LoggingPostProcessor implements BeanPostProcessor {
        final LifecycleLog log;
        LoggingPostProcessor(LifecycleLog log) { this.log = log; }
        @Override public Object afterInit(Object bean, String name) {
            log.add("afterInit:" + name);
            return bean;
        }
    }

    public static void main(String[] args) {
        MiniContainer container = new MiniContainer();
        container.register(CacheWarmup.class);
        container.register(OrderService.class);
        container.postProcessors.add(new LoggingPostProcessor(container.log));

        CacheWarmup warmup = (CacheWarmup) container.getBean("CacheWarmup");
        OrderService service = (OrderService) container.getBean("OrderService");

        // 1) 生命周期顺序：实例化 → BPP before → 初始化 → BPP after
        List<String> events = container.log.events;
        check(events.contains("instantiated:OrderService"), "应有实例化事件: " + events);
        check(events.indexOf("instantiated:OrderService") < events.indexOf("beforeInit:OrderService"), "BPP before 应在实例化后");
        check(events.indexOf("beforeInit:OrderService") < events.indexOf("postConstruct:OrderService.init"),
                "postConstruct 应在 BPP before 之后");
        check(events.indexOf("postConstruct:OrderService.init") < events.indexOf("afterPropertiesSet:OrderService"),
                "afterPropertiesSet 应在 postConstruct 之后");

        // 2) 构造器注入：OrderService 拿到 CacheWarmup
        check(service.warmup == warmup, "构造器注入应注入同一单例");

        // 3) 初始化回调生效
        check(service.ready, "@PostConstruct 应被调用");

        // 4) 单例：多次获取同一实例
        check(container.getBean("OrderService") == service, "默认单例");

        // 5) 销毁：DisposableBean 与 @PreDestroy
        container.close();
        check(service.destroyed, "dispose 应调用 destroy");
        check(events.stream().anyMatch(e -> e.startsWith("preDestroy:")), "应调用 @PreDestroy");
        check(events.stream().anyMatch(e -> e.startsWith("destroyed:")), "应调用 destroy");

        System.out.println("PASS SpringBeanDemo: instantiate -> BPP -> init -> afterInit -> singleton -> destroy");
    }
}