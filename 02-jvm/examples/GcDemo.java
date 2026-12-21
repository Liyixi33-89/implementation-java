import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class GcDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 堆上对象：可持有引用到其它对象。 */
    static final class HeapObject {
        final int id;
        HeapObject ref;
        int age;
        boolean promoted;

        HeapObject(int id) { this.id = id; }

        @Override public String toString() { return "Obj#" + id; }
    }

    /**
     * 简化可达性分析：从 GC Roots 出发标记，未被标记的就是垃圾。
     * 真实 JVM 的 GC Roots 包括线程栈局部变量、静态字段、JNI 引用等。
     */
    static Set<HeapObject> reachable(List<HeapObject> roots) {
        Set<HeapObject> marked = new HashSet<>();
        Deque<HeapObject> stack = new ArrayDeque<>(roots);
        while (!stack.isEmpty()) {
            HeapObject current = stack.pop();
            if (current == null || !marked.add(current)) continue;
            if (current.ref != null) stack.push(current.ref);
        }
        return marked;
    }

    static int collect(List<HeapObject> roots) {
        Set<HeapObject> live = reachable(roots);
        return live.size();
    }

    /** 简化分代：存活对象年龄 +1，达到阈值晋升老年代；新生代复制存活对象，老年代不参与 Minor GC。 */
    static void minorGc(List<HeapObject> young, int tenuringThreshold) {
        for (HeapObject obj : young) {
            if (obj.promoted) continue;
            obj.age++;
            if (obj.age >= tenuringThreshold) obj.promoted = true;
        }
    }

    public static void main(String[] args) {
        HeapObject root = new HeapObject(1);
        HeapObject child = new HeapObject(2);
        HeapObject grandChild = new HeapObject(3);
        root.ref = child;
        child.ref = grandChild;

        // 1) 可达性：从根出发的引用链都存活
        Set<HeapObject> live = reachable(List.of(root));
        check(live.size() == 3 && live.contains(grandChild), "引用链应全部可达");

        // 2) 不可达即垃圾：断开引用后不再标记
        child.ref = null;
        check(reachable(List.of(root)).size() == 2, "断开引用后应少一个可达对象");

        // 3) 循环引用不等于可达：互相引用但没有根可到达，会被回收
        HeapObject a = new HeapObject(10);
        HeapObject b = new HeapObject(11);
        a.ref = b;
        b.ref = a;
        check(reachable(List.of(root)).size() == 2, "无根循环引用应为不可达");
        check(reachable(List.of(a)).size() == 2, "有根循环引用应可达");

        // 4) 多个根：任一根本可达都存活
        List<HeapObject> roots = new ArrayList<>(List.of(root, a));
        check(reachable(roots).size() == 4, "两个根的可达集合应是并集");

        // 5) 晋升年龄：达到阈值后晋升老年代
        HeapObject young = new HeapObject(20);
        HeapObject old = new HeapObject(21);
        old.age = 15;
        old.promoted = true;
        for (int i = 0; i < 15; i++) minorGc(List.of(young, old), 15);
        check(young.age == 15 && young.promoted, "达到 age 阈值应晋升");
        check(old.promoted, "已晋升对象应留在老年代");

        // 6) 未达阈值不晋升
        HeapObject fresh = new HeapObject(30);
        for (int i = 0; i < 14; i++) minorGc(List.of(fresh), 15);
        check(fresh.age == 14 && !fresh.promoted, "未达阈值不应晋升");

        // 7) Minor GC 只处理新生代：可达对象被复制而不是被回收
        HeapObject survivor = new HeapObject(40);
        Set<HeapObject> before = reachable(List.of(survivor));
        minorGc(List.of(survivor), 15);
        check(survivor.age == 1 && reachable(List.of(survivor)).equals(before), "存活对象应保留并增加年龄");

        System.out.println("PASS GcDemo: GC Roots, reachability, cycles, promotion threshold, minor GC");
    }
}