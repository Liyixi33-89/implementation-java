public final class TaskLeaseDemo {
    static final class Task {
        long token;
        long deadline;
        boolean running;
        boolean done;
        synchronized long claim(long now, long duration) {
            if (duration <= 0) throw new IllegalArgumentException("租约必须正数");
            if (done || (running && now < deadline)) throw new IllegalStateException("不可抢占");
            running = true;
            deadline = now + duration;
            return ++token;
        }
        synchronized boolean complete(long ownerToken, long now) {
            if (done || !running || ownerToken != token || now >= deadline) return false;
            done = true;
            running = false;
            return true;
        }
    }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) {
        Task task = new Task();
        long first = task.claim(100, 10);
        long second = task.claim(111, 10);
        check(second > first, "token 应递增");
        check(!task.complete(first, 112), "旧执行者不得提交");
        check(task.complete(second, 112), "当前租约提交应成功");
        check(!task.complete(second, 113), "完成动作不得重复");
        Task expired = new Task();
        long expiredToken = expired.claim(0, 5);
        check(!expired.complete(expiredToken, 5), "租约边界已过期");
        System.out.println("PASS TaskLeaseDemo: lease, fencing token, stale worker rejection");
    }
}
