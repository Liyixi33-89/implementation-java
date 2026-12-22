import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class JvmOomDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 简化对象图：用于模拟 heap dump 的引用链查找。 */
    static final class Node {
        final String name;
        final Node parent; // 谁持有我（引用链）
        Node(String name, Node parent) { this.name = name; this.parent = parent; }
    }

    record LeakCandidate(String name, long sizeBytes, double retainedRatio, String chain) {}

    /** 从根集合做可达性统计，找出"保留了大量内存"的对象（模拟 MAT 的 Dominator/Retained Size）。 */
    static List<LeakCandidate> findLeakCandidates(Map<String, List<Node>> roots) {
        List<LeakCandidate> result = new ArrayList<>();
        Map<String, Long> sizeByName = new HashMap<>();
        for (List<Node> nodes : roots.values()) {
            for (Node node : nodes) sizeByName.merge(node.name, 1L, Long::sum);
        }
        long total = sizeByName.values().stream().mapToLong(Long::longValue).sum();
        for (Map.Entry<String, Long> entry : sizeByName.entrySet()) {
            long size = entry.getValue();
            double ratio = total == 0 ? 0 : (double) size / total;
            if (ratio > 0.5) {
                String chain = chainOf(roots, entry.getKey());
                result.add(new LeakCandidate(entry.getKey(), size, ratio, chain));
            }
        }
        return result;
    }

    static String chainOf(Map<String, List<Node>> roots, String targetName) {
        for (Map.Entry<String, List<Node>> entry : roots.entrySet()) {
            for (Node node : entry.getValue()) {
                if (!node.name.equals(targetName)) continue;
                StringBuilder chain = new StringBuilder();
                Node current = node;
                while (current != null) {
                    if (chain.length() > 0) chain.insert(0, " <- ");
                    chain.insert(0, current.name);
                    current = current.parent;
                }
                return "Root:" + entry.getKey() + " -> " + chain;
            }
        }
        return "unknown";
    }

    /** OOM 类型判断：依据错误消息特征。 */
    static String classify(String message) {
        if (message.contains("Java heap space")) return "HEAP_OOM";
        if (message.contains("Metaspace")) return "METASPACE_OOM";
        if (message.contains("Direct buffer memory")) return "DIRECT_MEMORY_OOM";
        if (message.contains("unable to create new native thread")) return "NATIVE_THREAD_OOM";
        if (message.contains("GC overhead limit exceeded")) return "GC_OVERHEAD";
        return "UNKNOWN";
    }

    public static void main(String[] args) {
        // 1) OOM 类型分类
        check("HEAP_OOM".equals(classify("java.lang.OutOfMemoryError: Java heap space")), "堆 OOM 分类错误");
        check("METASPACE_OOM".equals(classify("java.lang.OutOfMemoryError: Metaspace")), "元空间 OOM 分类错误");
        check("DIRECT_MEMORY_OOM".equals(classify("java.lang.OutOfMemoryError: Direct buffer memory")),
                "直接内存 OOM 分类错误");
        check("NATIVE_THREAD_OOM".equals(classify("java.lang.OutOfMemoryError: unable to create new native thread")),
                "线程数 OOM 分类错误");
        check("GC_OVERHEAD".equals(classify("java.lang.OutOfMemoryError: GC overhead limit exceeded")),
                "GC overhead 分类错误");

        // 2) 内存泄漏 vs 溢出：静态集合只增不减（根持有引用 → 无法回收）
        Map<String, List<Node>> roots = new HashMap<>();
        List<Node> staticCache = new ArrayList<>();
        roots.put("static-field:cache", staticCache);
        Node root = new Node("LeakingCache", null);
        for (int i = 0; i < 100; i++) staticCache.add(root);
        List<LeakCandidate> candidates = findLeakCandidates(roots);
        check(candidates.size() == 1 && candidates.get(0).name().equals("LeakingCache"),
                "应找到泄漏候选: " + candidates);
        check(candidates.get(0).retainedRatio() == 1.0, "保留比例应为 100%");
        check(candidates.get(0).chain().contains("Root:static-field:cache"), "引用链应指向静态字段: " + candidates.get(0).chain());

        // 3) 修复后：移除静态引用，对象可被回收（此处用空根模拟）
        roots.clear();
        check(findLeakCandidates(roots).isEmpty(), "移除根引用后不应有泄漏候选");

        // 4) ThreadLocal 未 remove：线程池线程长期存活导致泄漏（引用链：Thread -> ThreadLocalMap -> value）
        Map<String, List<Node>> threadRoots = new HashMap<>();
        Node threadLocalValue = new Node("ThreadLocalValue", new Node("ThreadLocalMap", new Node("Thread", null)));
        threadRoots.put("thread:pool-1", List.of(threadLocalValue));
        List<LeakCandidate> tl = findLeakCandidates(threadRoots);
        check(tl.get(0).chain().contains("Thread") && tl.get(0).chain().contains("ThreadLocalMap")
                        && tl.get(0).chain().contains("ThreadLocalValue"),
                "ThreadLocal 引用链应可追溯到 Thread/ThreadLocalMap/value: " + tl.get(0).chain());

        // 5) 排查步骤：先确认 OOM 类型，再看 heap dump 中支配树/最大保留对象
        String[][] steps = {
                {"1", "确认 OOM 全文与 GC 日志"},
                {"2", "开启 -XX:+HeapDumpOnOutOfMemoryError 获取 dump"},
                {"3", "看直方图（jmap -histo）找最大对象"},
                {"4", "按支配树/保留集找根因对象"},
                {"5", "沿引用链定位到代码（静态集合/ThreadLocal/缓存/监听器）"},
                {"6", "修复并回归验证（内存下降、GC 恢复）"}
        };
        check(steps.length == 6, "排查步骤应为 6 步");

        // 6) 预防：缓存要有上限与过期；ThreadLocal 用完 remove；连接/流关闭
        Map<String, Integer> boundedCache = new HashMap<>();
        boundedCache.put("k", 1);
        check(boundedCache.size() == 1, "有界缓存");

        System.out.println("PASS JvmOomDemo: OOM types, leak candidate + reference chain, ThreadLocal chain, checklist");
    }
}