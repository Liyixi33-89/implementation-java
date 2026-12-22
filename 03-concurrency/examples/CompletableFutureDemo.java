import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public final class CompletableFutureDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "cf-worker");
            t.setDaemon(true);
            return t;
        });
        try {
            // 1) supplyAsync + thenApply：异步计算后转换
            CompletableFuture<Integer> doubled = CompletableFuture
                    .supplyAsync(() -> 21, pool)
                    .thenApply(v -> v * 2);
            check(doubled.get(3, TimeUnit.SECONDS) == 42, "异步链结果错误");

            // 2) thenCompose：扁平化嵌套 Future
            CompletableFuture<Integer> chained = CompletableFuture
                    .supplyAsync(() -> 5, pool)
                    .thenCompose(v -> CompletableFuture.supplyAsync(() -> v + 10, pool));
            check(chained.get(3, TimeUnit.SECONDS) == 15, "thenCompose 错误");

            // 3) thenCombine：合并两个独立结果
            CompletableFuture<String> a = CompletableFuture.supplyAsync(() -> "A", pool);
            CompletableFuture<String> b = CompletableFuture.supplyAsync(() -> "B", pool);
            check(a.thenCombine(b, (x, y) -> x + y).get(3, TimeUnit.SECONDS).equals("AB"), "thenCombine 错误");

            // 4) allOf：并行执行全部任务后合并（3 个远程调用并行）
            AtomicInteger tasks = new AtomicInteger();
            List<CompletableFuture<Integer>> parts = List.of(
                    CompletableFuture.supplyAsync(() -> { tasks.incrementAndGet(); return 1; }, pool),
                    CompletableFuture.supplyAsync(() -> { tasks.incrementAndGet(); return 2; }, pool),
                    CompletableFuture.supplyAsync(() -> { tasks.incrementAndGet(); return 3; }, pool));
            CompletableFuture<Void> all = CompletableFuture.allOf(parts.toArray(CompletableFuture[]::new));
            int total = all.thenApply(v -> parts.stream()
                    .mapToInt(f -> f.join())   // 已完成，join 不会阻塞
                    .sum()).get(3, TimeUnit.SECONDS);
            check(total == 6 && tasks.get() == 3, "allOf 结果错误");

            // 5) 异常处理：exceptionally 提供兜底值
            CompletableFuture<String> recovered = CompletableFuture
                    .<String>supplyAsync(() -> { throw new IllegalStateException("db down"); }, pool)
                    .exceptionally(ex -> "fallback");
            check("fallback".equals(recovered.get(3, TimeUnit.SECONDS)), "exceptionally 兜底错误");

            // 6) handle：无论成功失败都处理
            CompletableFuture<String> handled = CompletableFuture
                    .<String>supplyAsync(() -> { throw new IllegalStateException("boom"); }, pool)
                    .handle((value, ex) -> value != null ? value : "handled:" + ex.getCause().getMessage());
            check("handled:boom".equals(handled.get(3, TimeUnit.SECONDS)), "handle 错误");

            // 7) 异常传播：未处理异常在 get() 时包成 ExecutionException
            CompletableFuture<String> failed = CompletableFuture
                    .supplyAsync(() -> { throw new IllegalStateException("x"); }, pool);
            boolean wrapped = false;
            try { failed.get(3, TimeUnit.SECONDS); }
            catch (Exception e) { wrapped = e instanceof java.util.concurrent.ExecutionException
                    && e.getCause() instanceof IllegalStateException; }
            check(wrapped, "异常应包装为 ExecutionException");

            // 8) 超时：orTimeout 让慢任务以 TimeoutException 失败，等待方不无限挂起
            CompletableFuture<String> slow = CompletableFuture.supplyAsync(() -> {
                try { Thread.sleep(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return "late";
            }, pool);
            boolean timeout = false;
            try { slow.orTimeout(100, TimeUnit.MILLISECONDS).join(); }
            catch (CompletionException e) { timeout = e.getCause() instanceof TimeoutException; }
            check(timeout, "orTimeout 应超时");

            // 9) 默认线程池 vs 自定义线程池：显式传 pool 避免占用公共池
            check(pool.submit(() -> 1).get(3, TimeUnit.SECONDS) == 1, "自定义池可用");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(3, TimeUnit.SECONDS);
        }

        System.out.println("PASS CompletableFutureDemo: apply/compose/combine/allOf, exceptionally/handle, timeout");
    }
}