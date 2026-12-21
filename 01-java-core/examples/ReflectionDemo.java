import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

public final class ReflectionDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Calculator {
        public int add(int a, int b) { return a + b; }
        public String fail() { throw new IllegalStateException("boom"); }
        private String secret() { return "hidden"; }
        public static int staticDouble(int x) { return x * 2; }
    }

    /** 白名单：只允许调用这些公开方法，防止任意反射调用。 */
    private static final Set<String> ALLOWED = Set.of("add", "fail", "staticDouble");

    static Object invokeAllowed(Object target, Class<?> type, String name, Class<?>[] paramTypes, Object... args)
            throws ReflectiveOperationException {
        if (!ALLOWED.contains(name)) throw new SecurityException("方法不在白名单: " + name);
        Method method = type.getMethod(name, paramTypes);
        return method.invoke(target, args);
    }

    public static void main(String[] args) throws Exception {
        Calculator calc = new Calculator();

        // getMethod 只找 public 方法（含继承）；getDeclaredMethod 可找任意可见性
        Method add = Calculator.class.getMethod("add", int.class, int.class);
        check("add".equals(add.getName()) && add.getParameterCount() == 2, "方法签名读取错误");
        check(((Integer) add.invoke(calc, 2, 3)) == 5, "反射调用结果错误");

        // 白名单内允许，白名单外拒绝
        check(((Integer) invokeAllowed(calc, Calculator.class, "add",
                new Class<?>[]{int.class, int.class}, 4, 5)) == 9, "白名单内调用失败");
        boolean blocked = false;
        try {
            invokeAllowed(calc, Calculator.class, "secret", new Class<?>[0]);
        } catch (SecurityException expected) {
            blocked = true;
        }
        check(blocked, "白名单外应被拒绝");

        // 静态方法：invoke 时 target 可为 null
        check(((Integer) invokeAllowed(null, Calculator.class, "staticDouble",
                new Class<?>[]{int.class}, 7)) == 14, "静态方法调用错误");

        // 方法不存在：NoSuchMethodException
        boolean notFound = false;
        try {
            Calculator.class.getMethod("missing", new Class<?>[0]);
        } catch (NoSuchMethodException expected) {
            notFound = true;
        }
        check(notFound, "方法不存在应抛 NoSuchMethodException");

        // 目标方法抛异常时，反射包装为 InvocationTargetException，必须取 getCause 才能看到根因
        boolean wrapped = false;
        try {
            invokeAllowed(calc, Calculator.class, "fail", new Class<?>[0]);
        } catch (InvocationTargetException expected) {
            wrapped = expected.getCause() instanceof IllegalStateException
                    && "boom".equals(expected.getCause().getMessage());
        }
        check(wrapped, "InvocationTargetException 应保留根因");

        // 私有方法：需要 setAccessible(true)，但白名单不允许通过反射访问私有
        Method secret = Calculator.class.getDeclaredMethod("secret");
        secret.setAccessible(true);
        check("hidden".equals(secret.invoke(calc)), "私有方法反射调用错误（仅演示，不用于业务）");

        // 反射无法访问不可变对象字段做任意修改（Java 21 有反射过滤限制，setAccessible 可能失败）
        check(List.of("a", "b").getClass() == List.of("a", "b").getClass(), "运行时类型一致");

        System.out.println("PASS ReflectionDemo: whitelist invoke, NoSuchMethodException, InvocationTargetException");
    }
}