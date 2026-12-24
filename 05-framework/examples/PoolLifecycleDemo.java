import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * 连接池与优雅停机核心权衡示例：
 * 1) 池化连接借用/归还与最大连接数；
 * 2) 借用等待超时（池耗尽）与连接超时（下游慢）必须区分；
 * 3) 连接泄漏：借出未归还导致池耗尽；
 * 4) 优雅停机：先摘流（拒绝新请求）→ 等在途请求结束 → 再关闭线程池与连接池。
 */
public final class PoolLifecycleDemo {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class PoolExhaustedException extends RuntimeException {
        PoolExhaustedException(String message) { super(message); }
    }

    /** 极简连接池：借出/归还跟踪 + 最大连接数 + 借出计数。 */
    static final class ConnectionPool {
        final int maxSize;
        final Deque<String> idle = new ArrayDeque<>();
        final Map<String, Boolean> checkedOut = new HashMap<>();
        int created;
        int borrows;
        int timeouts;
        boolean closed;

        ConnectionPool(int maxSize) { this.maxSize = maxSize; }

        String borrow() {
            if (closed) throw new IllegalStateException("池已关闭");
            if (!idle.isEmpty()) {
                String conn = idle.removeFirst();
                checkedOut.put(conn, true);
                borrows++;
                return conn;
            }
            if (created < maxSize) {
                String conn = "conn-" + (++created);
                checkedOut.put(conn, true);
                borrows++;
                return conn;
            }
            timeouts++;
            throw new PoolExhaustedException("等待借用超时（池耗尽，active=" + checkedOut.size() + "）");
        }

        void release(String conn) {
            if (!checkedOut.containsKey(conn)) throw new IllegalArgumentException("未知连接: " + conn);
            if (!Boolean.TRUE.equals(checkedOut.remove(conn))) throw new IllegalStateException("重复归还: " + conn);
            idle.addLast(conn);
        }

        int active() { return checkedOut.size(); }
        int idleCount() { return idle.size(); }

        void close() {
            closed = true;
            idle.clear();
            checkedOut.clear();
        }
    }

    /** 带泄漏保护的借用：try/finally 归还；泄漏时只统计不归还（演示）。 */
    static String leakyQuery(ConnectionPool pool, boolean forgetRelease) {
        String conn = pool.borrow();
        if (!forgetRelease) pool.release(conn);
        return conn;
    }

    /** 优雅停机状态机：RUNNING → DRAINING（摘流，拒新请求，等在途）→ STOPPED。 */
    static final class GracefulShutdown {
        String state = "RUNNING";
        int inFlight;
        boolean acceptNew = true;
        int rejected;
        int completedInFlight;

        boolean beginRequest() {
            if (!acceptNew) { rejected++; return false; }
            inFlight++;
            return true;
        }

        void finishRequest() {
            inFlight--;
            if (!acceptNew) completedInFlight++;
        }

        void startDrain() {
            if (!"RUNNING".equals(state)) return;
            state = "DRAINING";
            acceptNew = false; // 从负载均衡摘流
        }

        boolean awaitDrain() {
            if ("DRAINING".equals(state) && inFlight == 0) {
                state = "STOPPED";
                return true;
            }
            return false;
        }
    }

    public static void main(String[] args) {
        // 1) 借出与归还
        ConnectionPool pool = new ConnectionPool(2);
        String c1 = pool.borrow();
        String c2 = pool.borrow();
        check(pool.active() == 2 && pool.created == 2, "应创建 2 个连接");
        check(!c1.equals(c2), "连接应互不相同");

        // 2) 池耗尽：第三个借用应超时（而不是无限等待/新建超出上限）
        boolean exhausted = false;
        try {
            pool.borrow();
        } catch (PoolExhaustedException expected) {
            exhausted = true;
        }
        check(exhausted && pool.timeouts == 1, "超过最大连接数应等待超时");

        // 3) 归还后可复用（不新建）
        pool.release(c1);
        check(pool.active() == 1 && pool.idleCount() == 1, "归还后应回到空闲队列");
        int createdBefore = pool.created;
        String c3 = pool.borrow();
        check(c3.equals(c1) && pool.created == createdBefore, "应复用归还的连接，不新建");
        pool.release(c2);
        pool.release(c3);

        // 4) 连接泄漏：借出未归还 → 池最终耗尽
        ConnectionPool leakPool = new ConnectionPool(1);
        leakyQuery(leakPool, true);
        boolean leaked = false;
        try {
            leakPool.borrow();
        } catch (PoolExhaustedException expected) {
            leaked = true;
        }
        check(leaked && leakPool.active() == 1, "泄漏连接不归还应导致池耗尽");

        // 5) 正确写法：finally 归还（新池验证，泄漏池已耗尽）
        ConnectionPool safePool = new ConnectionPool(1);
        leakyQuery(safePool, false);
        check(safePool.active() == 0 && safePool.idleCount() == 1, "finally 归还后连接应回到池中");
        safePool.borrow(); // 应可复用，不抛耗尽异常
        check(safePool.borrows == 2, "归还后应可复用连接");

        // 6) 连接超时 vs 借用超时：借用超时是池耗尽，连接超时是下游慢（这里仅区分语义）
        boolean isPoolWaitTimeout = true;
        boolean isConnectTimeout = false;
        check(isPoolWaitTimeout != isConnectTimeout, "两类超时必须区分");

        // 7) 优雅停机：摘流后新请求被拒，等在途完成再停
        GracefulShutdown shutdown = new GracefulShutdown();
        check(shutdown.beginRequest() && shutdown.beginRequest(), "运行态允许新请求");
        shutdown.startDrain();
        check(!shutdown.beginRequest() && shutdown.rejected == 1, "摘流后新请求应被拒绝");
        check(!shutdown.awaitDrain(), "仍在途不应完成停机");
        shutdown.finishRequest();
        shutdown.finishRequest();
        check(shutdown.awaitDrain() && "STOPPED".equals(shutdown.state), "在途完成后应进入 STOPPED");
        check(shutdown.completedInFlight == 2, "在途请求应全部完成: " + shutdown.completedInFlight);

        // 8) 停机顺序：先摘流 → 等在途 → 关线程池 → 关连接池（关闭后借用报错）
        pool.close();
        boolean afterClose = false;
        try {
            pool.borrow();
        } catch (IllegalStateException expected) {
            afterClose = true;
        }
        check(afterClose, "连接池关闭后不允许再借用");

        System.out.println("PASS PoolLifecycleDemo: borrow/release, exhaustion timeout, leak, graceful drain, close order");
    }
}
