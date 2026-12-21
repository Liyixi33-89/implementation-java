import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

public final class AnnotationDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    @interface ReadOnly {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @Inherited
    @interface Auditable {
        String value() default "default";
    }

    static class Base {
        @ReadOnly
        String name = "a";
        @ReadOnly
        String status = "b";
        String mutable = "c";
    }

    @Auditable("order")
    static class Child extends Base {
        @ReadOnly
        int count = 1;
    }

    static final class ChildOfAuditable extends Child {
        String other = "x";
    }

    /** 扫描指定类的 @ReadOnly 字段（含继承字段，只扫子类可见的字段）。 */
    static List<String> readOnlyFields(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            if (field.isAnnotationPresent(ReadOnly.class)) names.add(field.getName());
        }
        return names;
    }

    public static void main(String[] args) throws Exception {
        check(readOnlyFields(Child.class).equals(List.of("count")), "只读字段扫描错误: " + readOnlyFields(Child.class));
        check(readOnlyFields(Base.class).equals(List.of("name", "status")), "基类扫描错误");

        // 字段上的 @ReadOnly 没有 @Inherited，所以子类 getDeclaredFields 不包含父类字段
        check(readOnlyFields(ChildOfAuditable.class).isEmpty(), "字段注解不会自动继承");

        // 类型注解 @Inherited：子类通过 getAnnotation 能查到父类上的 @Auditable
        Auditable direct = Child.class.getAnnotation(Auditable.class);
        check(direct != null && "order".equals(direct.value()), "直接注解读取错误");
        Auditable inherited = ChildOfAuditable.class.getAnnotation(Auditable.class);
        check(inherited != null && "order".equals(inherited.value()), "Inherited 注解应可继承");

        // @Retention 决定是否运行时可见：RUNTIME 可在反射读取；CLASS 会丢在运行期之外
        check(ReadOnly.class.getAnnotation(Retention.class).value() == RetentionPolicy.RUNTIME, "Retention 应为 RUNTIME");
        check(ReadOnly.class.getAnnotation(Target.class) != null, "Target 应存在");

        // 反射修改只读字段的示例（仅演示 @ReadOnly 是标记，不是语言强制不可变）
        Field name = Base.class.getDeclaredField("name");
        name.setAccessible(true);
        Base base = new Base();
        name.set(base, "changed");
        check("changed".equals(base.name), "标记注解不阻止反射修改");

        System.out.println("PASS AnnotationDemo: runtime scan, Retention, Target, Inherited");
    }
}