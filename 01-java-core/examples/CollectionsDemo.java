import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;

public final class CollectionsDemo {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        List<Integer> broken = new ArrayList<>(List.of(1, 2, 3, 4));
        boolean detected = false;
        try {
            for (Integer value : broken) {
                if (value == 1) broken.remove(value);
            }
        } catch (ConcurrentModificationException expected) { detected = true; }
        check(detected, "此单线程反例应被检测");
        List<Integer> values = new ArrayList<>(List.of(1, 2, 3, 4));
        var iterator = values.iterator();
        while (iterator.hasNext()) if (iterator.next() % 2 == 0) iterator.remove();
        check(values.equals(List.of(1, 3)), "Iterator 删除错误");
        values.remove(Integer.valueOf(1));
        check(values.equals(List.of(3)), "按值删除错误");
        List<Integer> original = List.of(0, 1, 2, 3);
        List<Integer> copy = new ArrayList<>(original);
        copy.removeIf(value -> value <= 0);
        check(copy.equals(List.of(1, 2, 3)) && original.size() == 4, "防御性拷贝错误");
        System.out.println("PASS CollectionsDemo: iteration, overload, defensive copy");
    }
}
