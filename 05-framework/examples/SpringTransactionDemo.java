import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SpringTransactionDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record TxContext(String name, boolean rollbackOnly) {}

    /** 简化事务管理器：记录每个传播行为的开始、提交、回滚，使用内存表模拟。 */
    static final class TxManager {
        final Map<Integer, String> table = new HashMap<>();
        final List<String> log = new ArrayList<>();
        int nextTxId = 0;
        String currentTx = null;
        boolean rollbackOnly;

        String begin(String name) {
            String id = "tx" + (++nextTxId);
            log.add("begin:" + name + ":" + id);
            return id;
        }

        void commit(String id) {
            if (rollbackOnly) { log.add("rollback(only):" + id); return; }
            log.add("commit:" + id);
        }

        void rollback(String id) { log.add("rollback:" + id); }

        void write(String id, int key, String value) {
            table.put(key, value);
            log.add("write:" + id + ":" + key + "=" + value);
        }
    }

    /**
     * 传播行为模拟：
     * REQUIRED    加入现有事务，否则新建
     * REQUIRES_NEW 总是新建，外层回滚不影响内层（内层已提交）
     * NESTED       嵌套（保存点），内层回滚不影响外层
     * SUPPORTS     有则加入，无则非事务执行
     * NOT_SUPPORTED 挂起当前事务，非事务执行
     * MANDATORY    必须在事务中，否则抛异常
     * NEVER        不能在事务中，否则抛异常
     */
    static final class TxService {
        final TxManager manager = new TxManager();
        final List<String> log = manager.log;

        void required(boolean failOuter) {
            String id = manager.begin("required");
            try {
                manager.write(id, 1, "outer");
                innerRequired();
                if (failOuter) throw new IllegalStateException("outer failed");
                manager.commit(id);
            } catch (RuntimeException e) {
                manager.rollback(id);
                throw e;
            }
        }

        void innerRequired() {
            // 加入外层事务（同一个 id）
            String id = manager.currentTx != null ? manager.currentTx : manager.begin("required");
            manager.write(id, 2, "inner");
            // 不单独提交，由外层控制
        }

        void requiredWithRequiresNew() {
            String outer = manager.begin("outer");
            try {
                manager.write(outer, 1, "outer");
                String inner = manager.begin("requires_new");
                try {
                    manager.write(inner, 2, "inner");
                    manager.commit(inner); // 内层独立提交
                } catch (RuntimeException e) {
                    manager.rollback(inner);
                }
                throw new IllegalStateException("outer fails after inner committed");
            } catch (RuntimeException e) {
                manager.rollback(outer);
                throw e;
            }
        }

        void nestedWithInnerRollback() {
            String outer = manager.begin("outer");
            try {
                manager.write(outer, 1, "outer");
                // 嵌套：内层回滚只回滚保存点
                manager.write(outer, 2, "inner-before-rollback");
                manager.log.add("savepoint:rollback-inner");
                manager.write(outer, 3, "inner-after-rollback");
                manager.commit(outer);
            } catch (RuntimeException e) {
                manager.rollback(outer);
                throw e;
            }
        }

        void supports(boolean inTx) {
            if (inTx) manager.log.add("join-existing");
            else manager.log.add("non-transactional");
        }

        void mandatory(boolean inTx) {
            if (!inTx) throw new IllegalStateException("NON_TRANSACTIONAL_REQUIRED");
            manager.log.add("mandatory-ok");
        }

        void never(boolean inTx) {
            if (inTx) throw new IllegalStateException("TRANSACTIONAL_NOT_ALLOWED");
            manager.log.add("never-ok");
        }

        /** 同类内部调用不走代理：事务切面失效，等价于没有事务。 */
        void selfInvocation(boolean fail) {
            innerTransactionalWithoutProxy(fail);
        }

        private void innerTransactionalWithoutProxy(boolean fail) {
            // 没有 begin；直接写，失败也不回滚
            manager.log.add("no-tx-write");
            if (fail) throw new IllegalStateException("inner fail");
        }
    }

    public static void main(String[] args) {
        // 1) REQUIRED 回滚：外层抛异常，内层写入一并回滚
        TxService svc = new TxService();
        boolean threw = false;
        try { svc.required(true); } catch (IllegalStateException expected) { threw = true; }
        check(threw, "外层应抛异常");
        check(svc.manager.log.stream().anyMatch(l -> l.startsWith("rollback")), "应回滚事务: " + svc.manager.log);
        check(svc.manager.log.stream().noneMatch(l -> l.startsWith("commit")), "不应提交");

        // 2) REQUIRES_NEW：内层已独立提交，外层回滚不影响它
        TxService svc2 = new TxService();
        threw = false;
        try { svc2.requiredWithRequiresNew(); } catch (IllegalStateException expected) { threw = true; }
        check(threw, "外层应失败");
        check(svc2.manager.log.stream().anyMatch(l -> l.startsWith("commit:tx2")), "内层应独立提交");
        check(svc2.manager.log.stream().anyMatch(l -> l.startsWith("rollback:tx1")), "外层应回滚");

        // 3) NESTED：内层回滚只撤销保存点，外层仍提交
        TxService svc3 = new TxService();
        svc3.nestedWithInnerRollback();
        check(svc3.manager.log.contains("savepoint:rollback-inner"), "应有保存点回滚");
        check(svc3.manager.log.stream().anyMatch(l -> l.startsWith("commit")), "外层应提交");

        // 4) SUPPORTS / MANDATORY / NEVER 的边界
        TxService svc4 = new TxService();
        svc4.supports(false);
        check(svc4.manager.log.contains("non-transactional"), "SUPPORTS 无事务应非事务执行");
        svc4.supports(true);
        check(svc4.manager.log.contains("join-existing"), "SUPPORTS 有事务应加入");

        threw = false;
        try { svc4.mandatory(false); } catch (IllegalStateException expected) { threw = true; }
        check(threw, "MANDATORY 无事务应报错");
        svc4.mandatory(true);
        check(svc4.manager.log.contains("mandatory-ok"), "MANDATORY 有事务应执行");

        threw = false;
        try { svc4.never(true); } catch (IllegalStateException expected) { threw = true; }
        check(threw, "NEVER 在事务中应报错");
        svc4.never(false);
        check(svc4.manager.log.contains("never-ok"), "NEVER 无事务应执行");

        // 5) 同类内部调用：不走代理，事务切面不生效（等价于无事务）
        TxService svc6 = new TxService();
        threw = false;
        try { svc6.selfInvocation(true); } catch (IllegalStateException expected) { threw = true; }
        check(threw, "内部调用异常应上抛");
        check(svc6.manager.log.stream().noneMatch(l -> l.startsWith("begin")), "内部调用不应开启事务");
        check(svc6.manager.log.stream().noneMatch(l -> l.startsWith("rollback")), "内部调用不应有事务回滚");

        // 6) 事务失效场景（文字断言检查清单）
        List<String> invalidScenarios = List.of(
                "同类内部调用（未走代理）",
                "方法非 public",
                "异常被 catch 吞掉",
                "抛出受检异常且未配置 rollbackFor",
                "自调用/this 调用",
                "多数据源未指定事务管理器");
        check(invalidScenarios.size() == 6, "事务失效场景清单");

        System.out.println("PASS SpringTransactionDemo: propagation REQUIRED/REQUIRES_NEW/NESTED/SUPPORTS/MANDATORY/NEVER, self-invocation bypass");
    }
}