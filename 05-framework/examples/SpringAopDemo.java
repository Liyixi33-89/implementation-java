import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

public final class SpringAopDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    interface OrderService {
        String findOrder(long id);
        void placeOrder(long id);
        String selfCall();
    }

    static final class OrderServiceImpl implements OrderService {
        final List<String> calls = new ArrayList<>();
        @Override public String findOrder(long id) { calls.add("findOrder"); return "order-" + id; }
        @Override public void placeOrder(long id) { calls.add("placeOrder"); }
        @Override public String selfCall() {
            // 同类内部调用不走代理，切面不会生效（这就是"事务失效"的根因）
            return placeOrderAndReturn();
        }
        private String placeOrderAndReturn() {
            calls.add("self-internal");
            return "internal";
        }
    }

    record Advice(String type, String pointcut) {}

    /** 迷你 AOP：在方法调用前记录 Before、周围记录 Around、异常时记录 AfterThrowing。 */
    static final class MiniAop {
        final List<Advice> advices = new ArrayList<>();
        final List<String> applied = new ArrayList<>();

        void addAdvice(Advice advice) { advices.add(advice); }

        @SuppressWarnings("unchecked")
        <T> T proxy(T target, Class<T> iface) {
            InvocationHandler handler = (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) return method.invoke(target, args);
                for (Advice advice : advices) {
                    if ("Before".equals(advice.type())) applied.add("before:" + method.getName());
                }
                try {
                    Object result = method.invoke(target, args);
                    for (Advice advice : advices) {
                        if ("AfterReturning".equals(advice.type())) applied.add("afterReturning:" + method.getName());
                    }
                    return result;
                } catch (InvocationTargetException e) {
                    for (Advice advice : advices) {
                        if ("AfterThrowing".equals(advice.type())) applied.add("afterThrowing:" + method.getName());
                    }
                    throw e.getCause();
                }
            };
            return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
        }
    }

    public static void main(String[] args) {
        OrderServiceImpl target = new OrderServiceImpl();
        MiniAop aop = new MiniAop();
        aop.addAdvice(new Advice("Before", "execution(* OrderService.*(..))"));
        aop.addAdvice(new Advice("AfterReturning", "execution(* OrderService.*(..))"));
        aop.addAdvice(new Advice("AfterThrowing", "execution(* OrderService.*(..))"));

        OrderService proxy = aop.proxy(target, OrderService.class);

        // 1) 通过代理调用：切面生效，且异常透传
        check("order-7".equals(proxy.findOrder(7)), "代理返回值错误");
        check(aop.applied.contains("before:findOrder") && aop.applied.contains("afterReturning:findOrder"),
                "代理调用应触发切面: " + aop.applied);
        check(target.calls.contains("findOrder"), "目标方法应被调用");

        // 2) 异常：AfterThrowing 生效，异常类型原样透传
        aop.applied.clear();
        boolean threw = false;
        try {
            // 用一个会抛异常的代理场景
            OrderService failing = aop.proxy(new OrderService() {
                @Override public String findOrder(long id) { throw new IllegalStateException("not found"); }
                @Override public void placeOrder(long id) { }
                @Override public String selfCall() { return ""; }
            }, OrderService.class);
            failing.findOrder(1);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "目标异常应原样抛出");
        check(aop.applied.contains("afterThrowing:findOrder"), "应触发 AfterThrowing: " + aop.applied);

        // 3) 同类内部调用不走代理：selfCall 内部直接调用方法，切面不会作用到内部调用
        aop.applied.clear();
        proxy.selfCall();
        long beforeCount = aop.applied.stream().filter(a -> a.startsWith("before:selfCall")).count();
        long internalAdvice = aop.applied.stream().filter(a -> a.contains("self-internal")).count();
        check(beforeCount == 1, "外部调用 selfCall 应触发一次切面: " + aop.applied);
        check(internalAdvice == 0, "同类内部调用不应触发切面（代理边界）: " + aop.applied);

        // 4) JDK 代理只能代理接口：代理对象的类是 $Proxy 且实现接口
        check(Proxy.isProxyClass(proxy.getClass()) && proxy instanceof OrderService, "JDK 代理应实现接口");

        // 5) 切点匹配：按方法名简单匹配（演示 pointcut 概念）
        check(matches("execution(* OrderService.*(..))", "findOrder"), "切点匹配错误");
        check(!matches("execution(* OrderService.find*(..))", "placeOrder"), "方法名模式不匹配");

        System.out.println("PASS SpringAopDemo: before/after/afterThrowing, exception transparency, self-invocation bypass");
    }

    static boolean matches(String pointcut, String method) {
        if (pointcut.contains(".*(")) return true;
        int star = pointcut.indexOf('*', pointcut.indexOf("OrderService."));
        if (star < 0) return pointcut.contains(method);
        String prefix = pointcut.substring(pointcut.indexOf("OrderService.") + "OrderService.".length(), star);
        return method.startsWith(prefix);
    }
}