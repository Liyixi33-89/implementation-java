import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

public final class EqualityDemo {
    record UserKey(long tenantId, long userId) {}

    static final class MutableKey {
        int id;
        MutableKey(int id) { this.id = id; }
        @Override public int hashCode() { return id; }
        @Override public boolean equals(Object other) {
            return other instanceof MutableKey key && id == key.id;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        Set<UserKey> keys = new HashSet<>();
        keys.add(new UserKey(1, 7));
        keys.add(new UserKey(1, 7));
        keys.add(new UserKey(2, 7));
        check(keys.size() == 2, "租户隔离或去重错误");
        check(new UserKey(1, 7).hashCode() == new UserKey(1, 7).hashCode(), "哈希契约错误");
        HashMap<MutableKey, String> map = new HashMap<>();
        MutableKey key = new MutableKey(1);
        map.put(key, "stored");
        key.id = 2;
        check(map.get(key) == null, "受控可变键反例应导致查找失效");
        check("FB".hashCode() == "Ea".hashCode(), "示例字符串应哈希冲突");
        check(!"FB".equals("Ea"), "哈希冲突不等于相等");
        System.out.println("PASS EqualityDemo: immutable key, mutation hazard, collision");
    }
}
