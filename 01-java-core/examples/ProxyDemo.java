import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

public final class ProxyDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    interface UserService {
        String findUser(long id);
        void fail();
        String toString();
    }

    static final class RealUserService implements UserService {
        @Override public String findUser(long id) { return "user-" + id; }
        @Override public void fail() { throw new IllegalStateException("db down"); }
        @Override public String toString() { return "RealUserService"; }
    }

    /** 耗时记录代理：拦截接口方法，异常透传（保留原异常），toString 等 Object 方法不拦截。 */
    static UserService timed(UserService target, List<String> calls) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return method.invoke(target, args);
            }
            calls.add(method.getName());
            long start = System.nanoTime();
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause(); // 异常透传：调用方看到原异常而不是 InvocationTargetException
            } finally {
                // 仅记录调用名，不记录耗时数值用于断言（时长不可测）
                calls.add("done:" + method.getName() + ":" + (System.nanoTime() >= start));
            }
        };
        return (UserService) Proxy.newProxyInstance(
                UserService.class.getClassLoader(),
                new Class<?>[]{UserService.class},
                handler);
    }

    public static void main(String[] args) {
        List<String> calls = new ArrayList<>();
        UserService proxy = timed(new RealUserService(), calls);

        check(proxy.findUser(7).equals("user-7"), "代理结果错误");
        check(calls.equals(List.of("findUser", "done:findUser:true")), "调用记录错误: " + calls);

        // 异常透传：原异常类型与消息应保留
        boolean transparent = false;
        try {
            proxy.fail();
        } catch (IllegalStateException expected) {
            transparent = "db down".equals(expected.getMessage());
        } catch (Throwable other) {
            transparent = false;
        }
        check(transparent, "异常应原样透传");

        // Object 方法（toString/equals/hashCode）透传，不进入业务记录
        calls.clear();
        check(proxy.toString().equals("RealUserService"), "toString 应透传");
        check(calls.isEmpty(), "Object 方法不应被业务拦截");

        // 代理类的类名包含 $Proxy，且不是目标类
        check(Proxy.isProxyClass(proxy.getClass()), "应识别为代理类");
        check(!proxy.getClass().equals(RealUserService.class), "代理应与目标类不同");

        // 只能代理接口：无法为普通类创建 JDK 动态代理（此处说明，不触发）
        check(proxy instanceof UserService, "代理必须实现接口");

        System.out.println("PASS ProxyDemo: interface proxy, timing hook, exception transparency, Object methods");
    }
}