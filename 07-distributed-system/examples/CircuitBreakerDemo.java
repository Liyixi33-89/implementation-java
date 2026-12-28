import java.util.concurrent.atomic.AtomicLong;

public final class CircuitBreakerDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    enum State { CLOSED, OPEN, HALF_OPEN }

    /**
     * 熔断器：滑动窗口内失败率超阈值 → OPEN；等待后 → HALF_OPEN 试探一个请求。
     * 状态迁移与试探许可用 synchronized 保护：多线程同时 allow() 进入 HALF_OPEN 时
     * 只有 halfOpenMaxCalls 个请求能拿到试探许可（否则并发下会放行超额试探）。
     */
    static final class CircuitBreaker {
        final int failureThreshold;
        final double failureRateThreshold;
        final long openForMs;
        final int halfOpenMaxCalls;
        State state = State.CLOSED;
        int windowCalls;
        int windowFailures;
        long openUntil;
        int halfOpenCalls;
        int halfOpenSuccesses;
        int rejected;
        int transitions;

        CircuitBreaker(int failureThreshold, double failureRateThreshold, long openForMs, int halfOpenMaxCalls) {
            this.failureThreshold = failureThreshold;
            this.failureRateThreshold = failureRateThreshold;
            this.openForMs = openForMs;
            this.halfOpenMaxCalls = halfOpenMaxCalls;
        }

        /** 是否允许调用（返回 false 表示快速失败）。synchronized：状态迁移与试探许可原子。 */
        synchronized boolean allow(long now) {
            if (state == State.OPEN) {
                if (now >= openUntil) {
                    state = State.HALF_OPEN;
                    halfOpenCalls = 0;
                    halfOpenSuccesses = 0;
                    transitions++;
                } else {
                    rejected++;
                    return false;
                }
            }
            if (state == State.HALF_OPEN) {
                if (halfOpenCalls >= halfOpenMaxCalls) { rejected++; return false; }
                halfOpenCalls++;
            }
            return true;
        }

        synchronized void record(boolean success, long now) {
            if (state == State.HALF_OPEN) {
                if (success) {
                    halfOpenSuccesses++;
                    if (halfOpenSuccesses >= halfOpenMaxCalls) {
                        state = State.CLOSED;
                        windowCalls = 0;
                        windowFailures = 0;
                        transitions++;
                    }
                } else {
                    state = State.OPEN;
                    openUntil = now + openForMs;
                    transitions++;
                }
                return;
            }
            if (state != State.CLOSED) return;
            windowCalls++;
            if (!success) windowFailures++;
            double rate = windowCalls == 0 ? 0 : (double) windowFailures / windowCalls;
            if (windowCalls >= failureThreshold && rate >= failureRateThreshold) {
                state = State.OPEN;
                openUntil = now + openForMs;
                transitions++;
            }
        }
    }

    /** 超时隔离：下游慢 → 超时返回而不是无限等待（用 deadline 模拟）。 */
    static String callWithTimeout(long now, long timeoutMs, long downstreamCostMs, String result) {
        if (now + timeoutMs < downstreamCostMs) return "TIMEOUT";
        return result;
    }

    /** 舱壁隔离：每个下游独立线程池/信号量，一个慢下游不拖垮其他。 */
    static final class Bulkhead {
        final int maxConcurrent;
        int inFlight;
        int rejected;

        Bulkhead(int maxConcurrent) { this.maxConcurrent = maxConcurrent; }

        boolean acquire() {
            if (inFlight >= maxConcurrent) { rejected++; return false; }
            inFlight++;
            return true;
        }

        void release() { inFlight--; }
    }

    public static void main(String[] args) throws Exception {
        // 1) 正常阶段：CLOSED，允许调用
        CircuitBreaker breaker = new CircuitBreaker(5, 0.5, 1000, 1);
        check(breaker.allow(0), "CLOSED 应允许");
        breaker.record(true, 0);
        check(breaker.state == State.CLOSED, "成功不应熔断");

        // 2) 失败率超阈值：窗口 5 次里 3 次失败（60% >= 50%）→ OPEN；未满窗口不熔断
        CircuitBreaker threshold = new CircuitBreaker(5, 0.5, 1000, 1);
        threshold.allow(0); threshold.record(true, 0);
        threshold.allow(1); threshold.record(true, 1);
        threshold.allow(2); threshold.record(false, 2);
        threshold.allow(3); threshold.record(false, 3);
        check(threshold.state == State.CLOSED, "窗口未满 5 次不应熔断: " + threshold.state);
        threshold.allow(4); threshold.record(false, 4);
        check(threshold.state == State.OPEN, "失败率 60% 应熔断: " + threshold.state);
        breaker = threshold;

        // 3) OPEN 期间快速失败，不调用下游
        int rejectedBefore = breaker.rejected;
        check(!breaker.allow(10), "OPEN 应快速失败");
        check(breaker.rejected == rejectedBefore + 1, "应记录拒绝次数");

        // 4) 等待窗口后进入 HALF_OPEN，允许受限试探（熔断发于 t=4，openUntil=1004）
        check(!breaker.allow(1003), "等待期未满应仍快速失败");
        check(breaker.allow(1004), "等待后应进入 HALF_OPEN 允许试探");
        check(breaker.state == State.HALF_OPEN, "状态应为 HALF_OPEN");
        check(!breaker.allow(1005), "HALF_OPEN 试探数满后应拒绝");

        // 5) HALF_OPEN 成功 → 恢复 CLOSED
        breaker.record(true, 1006);
        check(breaker.state == State.CLOSED, "试探成功应恢复 CLOSED");

        // 6) HALF_OPEN 失败 → 重新 OPEN
        CircuitBreaker b2 = new CircuitBreaker(2, 0.5, 1000, 1);
        b2.allow(0); b2.record(false, 0);
        b2.allow(0); b2.record(false, 0);
        check(b2.state == State.OPEN, "应熔断");
        check(b2.allow(1000), "进入 HALF_OPEN");
        b2.record(false, 1000);
        check(b2.state == State.OPEN, "试探失败应重新 OPEN");
        check(b2.openUntil == 2000, "重新 OPEN 应刷新等待时间: " + b2.openUntil);

        // 7) 超时：下游耗时 500ms 超过 300ms 预算 → 超时
        check(callWithTimeout(0, 300, 500, "OK").equals("TIMEOUT"), "超过预算应超时");
        check(callWithTimeout(0, 300, 200, "OK").equals("OK"), "预算内应成功");

        // 8) 舱壁隔离：慢下游占满 2 个并发，第三个被拒绝，但不影响其他下游
        Bulkhead bulkhead = new Bulkhead(2);
        check(bulkhead.acquire() && bulkhead.acquire(), "前两个应取得槽位");
        check(!bulkhead.acquire(), "第三个应被拒绝");
        Bulkhead other = new Bulkhead(2);
        check(other.acquire(), "其他下游不受影响");
        bulkhead.release();
        check(bulkhead.acquire(), "释放后应可再获取");

        // 9) 状态迁移计数：CLOSED→OPEN→HALF_OPEN→CLOSED
        check(b2.transitions >= 3, "应记录状态迁移次数: " + b2.transitions);

        // 10) 并发试探许可：16 线程同时进入 HALF_OPEN 抢 halfOpenMaxCalls=2 → 只有 2 个能拿许可
        CircuitBreaker race = new CircuitBreaker(1, 0.5, 1000, 2);
        race.allow(0); race.record(false, 0); // 窗口 1 次失败 → OPEN，openUntil=1000
        java.util.concurrent.atomic.AtomicInteger granted = new java.util.concurrent.atomic.AtomicInteger();
        int threads = 16;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(threads);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                        if (race.allow(1000)) granted.incrementAndGet();
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check(done.await(10, java.util.concurrent.TimeUnit.SECONDS), "并发试探超时");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        check(granted.get() == 2, "HALF_OPEN 并发试探不得超过上限 2: " + granted.get());
        check(race.state == State.HALF_OPEN, "应停在 HALF_OPEN 等待试探结果");

        System.out.println("PASS CircuitBreakerDemo: open on failure rate, fast fail, half-open probe, reopen, timeout, bulkhead");
    }
}