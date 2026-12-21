import java.util.ArrayList;
import java.util.List;

public final class GenericsDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** PECS：生产用 extends，消费用 super。源不变、目标只写入。 */
    static <T> void copy(List<? super T> dst, List<? extends T> src) {
        for (T value : src) dst.add(value);
    }

    static <T> T firstOr(List<T> list, T fallback) {
        return list.isEmpty() ? fallback : list.get(0);
    }

    static <N extends Number> double sum(List<N> values) {
        double total = 0;
        for (N value : values) total += value.doubleValue();
        return total;
    }

    public static void main(String[] args) {
        List<Integer> src = List.of(1, 2, 3);
        List<Number> dst = new ArrayList<>();
        copy(dst, src);
        check(dst.equals(List.of(1, 2, 3)), "copy 结果错误");

        // ? super 允许目标为父类型；? extends 禁止向源列表写入（编译期即拒，无法在此演示）
        List<Object> objects = new ArrayList<>();
        copy(objects, src);
        check(objects.size() == 3, "写入父类型列表失败");

        check(firstOr(List.<String>of(), "none").equals("none"), "空列表回退错误");
        check(sum(List.of(1, 2, 3)) == 6.0, "上界求和错误");
        check(sum(List.of(0.5, 0.25)) == 0.75, "上界应为 Number 的任意子类型");

        // 类型擦除：运行时只存在 List，元素类型不可见
        Object listA = new ArrayList<String>();
        Object listB = new ArrayList<Integer>();
        check(listA.getClass() == listB.getClass(), "擦除后运行时类型应相同");

        // 无法在运行时判断泛型参数（只能判断原始类型）
        Object raw = List.of("a");
        check(raw instanceof List<?>, "只能对通配符形式做 instanceof");

        // new T() / T[] 不可直接创建；需由调用方传 Class<T> 工厂
        check(new String[0].getClass() == String[].class, "数组类型由 Class 承载");

        System.out.println("PASS GenericsDemo: PECS, bounded type param, erasure, factories");
    }
}