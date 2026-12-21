import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

public final class OptionalDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static Optional<String> findUser(long id) {
        return id == 1 ? Optional.of("alice") : Optional.empty();
    }

    static String computedDefault(AtomicInteger calls) {
        calls.incrementAndGet();
        return "default";
    }

    public static void main(String[] args) {
        // orElse 总是求值；orElseGet 只在为空时求值
        AtomicInteger eagerCalls = new AtomicInteger();
        String eager = findUser(1).orElse(computedDefault(eagerCalls));
        check("alice".equals(eager) && eagerCalls.get() == 1, "orElse 应总是求值");

        AtomicInteger lazyCalls = new AtomicInteger();
        String lazy = findUser(1).orElseGet(() -> computedDefault(lazyCalls));
        check("alice".equals(lazy) && lazyCalls.get() == 0, "orElseGet 非空时不应求值");

        AtomicInteger missCalls = new AtomicInteger();
        String miss = findUser(2).orElseGet(() -> computedDefault(missCalls));
        check("default".equals(miss) && missCalls.get() == 1, "orElseGet 为空时应求值");

        // map / filter / flatMap
        check(findUser(1).map(String::toUpperCase).orElse("").equals("ALICE"), "map 错误");
        check(findUser(1).filter(name -> name.startsWith("b")).isEmpty(), "filter 应为空");
        check(findUser(2).map(String::toUpperCase).isEmpty(), "空值 map 应为空");

        // orElseThrow：显式失败，优于返回 null
        boolean thrown = false;
        try {
            findUser(2).orElseThrow(() -> new IllegalStateException("user not found"));
        } catch (IllegalStateException expected) {
            thrown = true;
        }
        check(thrown, "orElseThrow 应抛异常");

        // ofNullable 接受 null，of 拒绝 null
        check(Optional.ofNullable(null).isEmpty(), "ofNullable(null) 应为空");
        boolean rejected = false;
        try { Optional.of(null); } catch (NullPointerException expected) { rejected = true; }
        check(rejected, "Optional.of(null) 应抛 NPE");

        // Optional 不应用作字段/参数；这是返回类型约定（此处在注释说明，不违反编译）
        // ifPresent 适合副作用，但返回 Optional 的方法应尽量链式无副作用
        StringBuilder sb = new StringBuilder();
        findUser(1).ifPresent(sb::append);
        check(sb.toString().equals("alice"), "ifPresent 错误");

        System.out.println("PASS OptionalDemo: orElse vs orElseGet, map/filter, orElseThrow");
    }
}