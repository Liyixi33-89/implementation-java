import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SpringIntroDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface Component {
    }

    /** 迷你容器：按类型注册单例，构造器注入，依赖缺失时明确失败。 */
    static final class MiniContainer {
        final Map<Class<?>, Class<?>> definitions = new LinkedHashMap<>();
        final Map<Class<?>, Object> instances = new LinkedHashMap<>();

        <T> void register(Class<T> type, Class<?> implementation) {
            if (!type.isAssignableFrom(implementation)) {
                throw new IllegalArgumentException(implementation + " does not implement " + type);
            }
            definitions.put(type, implementation);
        }

        @SuppressWarnings("unchecked")
        <T> T get(Class<T> type) {
            Object existing = instances.get(type);
            if (existing != null) return (T) existing;
            Class<?> implementation = definitions.get(type);
            if (implementation == null) throw new IllegalStateException("no bean registered for " + type.getName());
            Object instance = construct(implementation);
            instances.put(type, instance);
            return (T) instance;
        }

        private Object construct(Class<?> implementation) {
            Constructor<?>[] constructors = implementation.getDeclaredConstructors();
            if (constructors.length != 1) {
                throw new IllegalStateException("need exactly one constructor: " + implementation.getName());
            }
            Constructor<?> constructor = constructors[0];
            Class<?>[] parameters = constructor.getParameterTypes();
            Object[] args = new Object[parameters.length];
            for (int i = 0; i < parameters.length; i++) args[i] = get(parameters[i]);
            try {
                constructor.setAccessible(true);
                return constructor.newInstance(args);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("construct failed: " + implementation.getName(), failure);
            }
        }
    }

    interface OrderRepository {
        void save(String orderNo, BigDecimal amount);
    }

    interface PaymentGateway {
        boolean pay(String orderNo, BigDecimal amount);
    }

    static final class InMemoryRepository implements OrderRepository {
        final Map<String, BigDecimal> saved = new LinkedHashMap<>();
        @Override public void save(String orderNo, BigDecimal amount) { saved.put(orderNo, amount); }
    }

    static final class FakeGateway implements PaymentGateway {
        @Override public boolean pay(String orderNo, BigDecimal amount) { return amount.signum() > 0; }
    }

    static final class AlwaysFailGateway implements PaymentGateway {
        @Override public boolean pay(String orderNo, BigDecimal amount) { return false; }
    }

    /** 业务编排：只依赖接口，不处理 HTTP（没有 HttpExchange 之类的参数/字段）。 */
    @Component
    static final class OrderService {
        private final OrderRepository repository;
        private final PaymentGateway gateway;

        OrderService(OrderRepository repository, PaymentGateway gateway) {
            this.repository = repository;
            this.gateway = gateway;
        }

        String place(String orderNo, BigDecimal amount) {
            if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("amount must be > 0");
            if (!gateway.pay(orderNo, amount)) return "PAYMENT_FAILED";
            repository.save(orderNo, amount);
            return "OK";
        }
    }

    public static void main(String[] args) throws Exception {
        MiniContainer container = new MiniContainer();
        container.register(OrderRepository.class, InMemoryRepository.class);
        container.register(PaymentGateway.class, FakeGateway.class);
        container.register(OrderService.class, OrderService.class);

        OrderService service = container.get(OrderService.class);
        check("OK".equals(service.place("O1", new BigDecimal("10.00"))), "正常下单应成功");
        InMemoryRepository repo = (InMemoryRepository) container.get(OrderRepository.class);
        check(repo.saved.containsKey("O1"), "订单应写入仓储");

        // 依赖可替换：换成总是失败的网关，业务类无需修改
        MiniContainer failing = new MiniContainer();
        failing.register(OrderRepository.class, InMemoryRepository.class);
        failing.register(PaymentGateway.class, AlwaysFailGateway.class);
        failing.register(OrderService.class, OrderService.class);
        OrderService failingService = failing.get(OrderService.class);
        check("PAYMENT_FAILED".equals(failingService.place("O2", new BigDecimal("5.00"))), "失败网关应返回失败");
        InMemoryRepository failingRepo = (InMemoryRepository) failing.get(OrderRepository.class);
        check(!failingRepo.saved.containsKey("O2"), "支付失败不应写入仓储");

        // 单例：同一类型多次获取应返回同一实例
        check(container.get(OrderService.class) == service, "默认应为单例");

        // 依赖缺失：注册不完整时明确失败，而不是返回 null
        MiniContainer broken = new MiniContainer();
        broken.register(OrderService.class, OrderService.class);
        boolean missing = false;
        try { broken.get(OrderService.class); } catch (IllegalStateException expected) { missing = true; }
        check(missing, "依赖缺失应抛异常");

        // 业务类不应直接处理 HTTP 协议类型
        boolean noHttp = true;
        for (Class<?> type : OrderService.class.getDeclaredClasses()) noHttp = noHttp; // no nested web types
        for (java.lang.reflect.Field field : OrderService.class.getDeclaredFields()) {
            if (field.getType().getName().contains("HttpExchange")) noHttp = false;
        }
        for (java.lang.reflect.Constructor<?> ctor : OrderService.class.getDeclaredConstructors()) {
            for (Class<?> p : ctor.getParameterTypes()) {
                if (p.getName().contains("HttpExchange")) noHttp = false;
            }
        }
        check(noHttp, "业务类不应依赖 HTTP 协议类型");

        System.out.println("PASS SpringIntroDemo: constructor injection, interface swap, singleton, missing dep, no HTTP in service");
    }
}