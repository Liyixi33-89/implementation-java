import java.util.ArrayList;
import java.util.List;

public final class RecordDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 紧凑构造器做校验与防御性拷贝，组件仍可被外部修改时要做 List.copyOf。 */
    record OrderItem(String sku, int quantity, List<String> tags) {
        OrderItem {
            if (sku == null || sku.isBlank()) throw new IllegalArgumentException("sku 不能为空");
            if (quantity <= 0) throw new IllegalArgumentException("数量必须为正");
            tags = List.copyOf(tags); // 拷贝后不可变，外部持有的列表不再影响 record
        }
    }

    record MutableHolder(List<String> tags) {} // 反例：浅不可变，外部仍能改到它

    public static void main(String[] args) {
        List<String> source = new ArrayList<>(List.of("promo"));
        OrderItem item = new OrderItem("A", 2, source);
        source.add("hack");
        check(item.tags().equals(List.of("promo")), "防御性拷贝应阻止外部修改");
        boolean immutable = false;
        try { item.tags().add("x"); } catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "List.copyOf 结果不可变");

        List<String> leak = new ArrayList<>(List.of("promo"));
        MutableHolder holder = new MutableHolder(leak);
        leak.add("hack");
        check(holder.tags().size() == 2, "浅不可变 record 会被外部修改");

        boolean rejected = false;
        try { new OrderItem("", 1, List.of()); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "紧凑构造器应校验");
        check(new OrderItem("A", 2, List.of("promo")).equals(item), "record 值相等");
        System.out.println("PASS RecordDemo: compact constructor, defensive copy, shallow immutability");
    }
}