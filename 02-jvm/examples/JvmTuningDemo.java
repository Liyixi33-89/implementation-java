import java.util.ArrayList;
import java.util.List;

public final class JvmTuningDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟一段 GC 日志事件（真实 JVM 用 -Xlog:gc* 输出）。 */
    record GcEvent(long timeMs, long pauseMs, long youngBefore, long youngAfter, long oldBefore, long oldAfter) {
        long youngFreed() { return youngBefore - youngAfter; }
        long oldDelta() { return oldAfter - oldBefore; }
        boolean full() { return oldAfter < oldBefore && oldBefore > 0; }
    }

    record Analysis(double avgPause, long maxPause, double gcFrequencyPerMinute, boolean memoryLeakSuspect,
                    String diagnosis) {}

    static Analysis analyze(List<GcEvent> events, long durationMs) {
        if (events.isEmpty()) throw new IllegalArgumentException("no events");
        double totalPause = 0;
        long maxPause = 0;
        for (GcEvent event : events) {
            totalPause += event.pauseMs();
            maxPause = Math.max(maxPause, event.pauseMs());
        }
        double avgPause = totalPause / events.size();
        double perMinute = events.size() * 60_000.0 / durationMs;

        // 判断是否怀疑内存泄漏：老年代只增不减（每次 Young GC 后 oldAfter 都变大）
        boolean leak = true;
        long firstOld = events.get(0).oldAfter();
        long lastOld = events.get(events.size() - 1).oldAfter();
        long oldGrowth = lastOld - firstOld;
        for (int i = 1; i < events.size(); i++) {
            if (events.get(i).oldAfter() <= events.get(i - 1).oldAfter()) { leak = false; break; }
        }
        String diagnosis;
        if (leak && oldGrowth > 0) diagnosis = "老年代持续增长，疑似内存泄漏或对象晋升过快";
        else if (avgPause > 200 || maxPause > 1000) diagnosis = "停顿过长，检查 Full GC 与堆/收集器参数";
        else if (perMinute > 20 && events.size() > 10) diagnosis = "Young GC 过于频繁，检查分配速率与新生代大小";
        else diagnosis = "GC 正常，无异常信号";
        return new Analysis(avgPause, maxPause, perMinute, leak && oldGrowth > 0, diagnosis);
    }

    /** 计算不同堆大小下的理论容量（仅示意，不是实测）。 */
    static long heapForYoung(int newGenMb, int survivorRatio, int oldSizeMb) {
        // 新生代 = Eden + 2*Survivor；Survivor 大小由 NewRatio/SurvivorRatio 推导，这里直接给分区
        int survivor = newGenMb / (survivorRatio + 2);
        int eden = newGenMb - 2 * survivor;
        return eden + 2L * survivor + oldSizeMb;
    }

    public static void main(String[] args) {
        // 1) GC 日志分析：正常的 Young GC（老年代不变）
        List<GcEvent> healthy = new ArrayList<>();
        for (int i = 0; i < 10; i++) healthy.add(new GcEvent(i * 1000L, 20, 400, 50, 200, 200));
        Analysis healthyAnalysis = analyze(healthy, 10_000);
        check(!healthyAnalysis.memoryLeakSuspect() && healthyAnalysis.diagnosis().contains("GC 正常"),
                "健康 GC 诊断错误: " + healthyAnalysis);

        // 2) 停顿过长：Full GC 停顿 1500ms
        List<GcEvent> longPause = new ArrayList<>();
        for (int i = 0; i < 5; i++) longPause.add(new GcEvent(i * 1000L, 20, 400, 50, 200, 200));
        longPause.add(new GcEvent(6000, 1500, 200, 100, 900, 300));
        Analysis pauseAnalysis = analyze(longPause, 10_000);
        check(pauseAnalysis.maxPause() == 1500 && pauseAnalysis.diagnosis().contains("停顿过长"),
                "长停顿诊断错误: " + pauseAnalysis);

        // 3) 频繁 Young GC：一分钟 60 次
        List<GcEvent> frequent = new ArrayList<>();
        for (int i = 0; i < 60; i++) frequent.add(new GcEvent(i * 1000L, 10, 400, 50, 200, 200));
        Analysis frequentAnalysis = analyze(frequent, 60_000);
        check(frequentAnalysis.gcFrequencyPerMinute() >= 60 && frequentAnalysis.diagnosis().contains("频繁"),
                "频繁 GC 诊断错误: " + frequentAnalysis);

        // 4) 疑似内存泄漏：老年代每次都在增长
        List<GcEvent> leaky = new ArrayList<>();
        for (int i = 1; i <= 10; i++) leaky.add(new GcEvent(i * 1000L, 30, 400, 50, 200, 200 + i * 30L));
        Analysis leakAnalysis = analyze(leaky, 10_000);
        check(leakAnalysis.memoryLeakSuspect() && leakAnalysis.diagnosis().contains("老年代"),
                "内存泄漏诊断错误: " + leakAnalysis);

        // 5) 参数推导：新生代 512MB × (survivorRatio=8) + 老年代 2048MB → 总堆约 2560MB
        long heap = heapForYoung(512, 8, 2048);
        check(heap == 2560, "堆容量计算错误: " + heap);

        // 6) 调优原则：先测量再调参；不要盲目 -Xmn 固定新生代
        List<GcEvent> empty = List.of();
        boolean rejected = false;
        try { analyze(empty, 1000); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "空日志应拒绝");

        // 7) 参数建议（仅作为观察维度）：-Xms=-Xmx 避免动态增长；-XX:+HeapDumpOnOutOfMemoryError
        check(healthyAnalysis.avgPause() == 20.0, "平均停顿错误");
        check(healthyAnalysis.gcFrequencyPerMinute() > 0, "GC 频率应为正");

        System.out.println("PASS JvmTuningDemo: GC log analysis, leak/pause/frequency diagnosis, heap sizing");
    }
}