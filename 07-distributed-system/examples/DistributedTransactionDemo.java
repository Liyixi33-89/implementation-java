import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分布式事务模式对照实验：TCC（Try-Confirm-Cancel）与 Saga（正向 + 逆向补偿）。
 * 重点演示：空回滚、悬挂防护、幂等、失败补偿、部分状态可见窗口。
 */
public final class DistributedTransactionDemo {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** TCC 参与者状态：记录分支控制态以防空回滚和防悬挂。 */
    enum BranchState { NONE, TRIED, CONFIRMED, CANCELLED }

    static final class TccAccount {
        int available;
        int frozen;
        final Map<String, BranchState> branches = new HashMap<>();
        final Map<String, Integer> amounts = new HashMap<>();

        TccAccount(int available) { this.available = available; }

        /** Try：检查并冻结资源；若已处于 CANCELLED（曾空回滚），拒绝悬挂 Try。 */
        boolean tryReserve(String xid, int amount) {
            if (amount <= 0) throw new IllegalArgumentException("amount must be positive");
            BranchState state = branches.getOrDefault(xid, BranchState.NONE);
            if (state == BranchState.TRIED || state == BranchState.CONFIRMED) return true; // 幂等
            if (state == BranchState.CANCELLED) return false; // 防悬挂：Cancel 先到过
            if (available < amount) return false;
            available -= amount;
            frozen += amount;
            branches.put(xid, BranchState.TRIED);
            amounts.put(xid, amount);
            return true;
        }

        /** Confirm：从 frozen 实扣；必须幂等。 */
        boolean confirm(String xid) {
            BranchState state = branches.getOrDefault(xid, BranchState.NONE);
            if (state == BranchState.CONFIRMED) return true;
            if (state != BranchState.TRIED) return false;
            int amount = amounts.get(xid);
            frozen -= amount;
            branches.put(xid, BranchState.CONFIRMED);
            return true;
        }

        /** Cancel：释放 frozen；若 Try 从未执行（NONE），记录 CANCELLED 并返回成功（空回滚 + 防悬挂）。 */
        boolean cancel(String xid) {
            BranchState state = branches.getOrDefault(xid, BranchState.NONE);
            if (state == BranchState.CANCELLED) return true; // 幂等
            if (state == BranchState.NONE) {
                branches.put(xid, BranchState.CANCELLED); // 记录空回滚标记，拦截后续迟到的 Try
                return true;
            }
            if (state != BranchState.TRIED) return false;
            int amount = amounts.get(xid);
            frozen -= amount;
            available += amount;
            branches.put(xid, BranchState.CANCELLED);
            return true;
        }
    }

    /** Saga 编排：每步有正向动作与补偿动作；第 K 步失败时按逆序补偿 1..K-1。 */
    static final class SagaOrchestrator {
        record Step(String name, java.util.function.BooleanSupplier forward, Runnable compensate) {}
        final List<Step> steps = new ArrayList<>();
        final List<String> trace = new ArrayList<>();

        SagaOrchestrator add(String name, java.util.function.BooleanSupplier forward, Runnable compensate) {
            steps.add(new Step(name, forward, compensate));
            return this;
        }

        boolean execute() {
            List<Step> succeeded = new ArrayList<>();
            for (Step step : steps) {
                trace.add("do:" + step.name());
                if (step.forward().getAsBoolean()) {
                    succeeded.add(step);
                } else {
                    for (int i = succeeded.size() - 1; i >= 0; i--) {
                        Step s = succeeded.get(i);
                        trace.add("compensate:" + s.name());
                        s.compensate().run();
                    }
                    return false;
                }
            }
            return true;
        }
    }

    public static void main(String[] args) {
        // 1) TCC 正常路径：Try → Confirm，余额实扣
        TccAccount account = new TccAccount(100);
        check(account.tryReserve("tx-1", 30), "Try 应成功");
        check(account.available == 70 && account.frozen == 30, "Try 应冻结 30");
        check(account.tryReserve("tx-1", 30), "Try 重复应幂等");
        check(account.frozen == 30, "重复 Try 不得重复冻结");
        check(account.confirm("tx-1") && account.confirm("tx-1"), "Confirm 应幂等");
        check(account.available == 70 && account.frozen == 0, "Confirm 后冻结归零");

        // 2) TCC 失败回滚：Try → Cancel，冻结归还可用
        check(account.tryReserve("tx-2", 20), "tx-2 Try 应成功");
        check(account.cancel("tx-2") && account.cancel("tx-2"), "Cancel 应幂等");
        check(account.available == 70 && account.frozen == 0, "Cancel 后余额应归还");

        // 3) 空回滚 + 防悬挂：Try 未到先收到 Cancel → 记 CANCELLED；随后迟到 Try 被拒绝
        TccAccount hangGuard = new TccAccount(100);
        check(hangGuard.cancel("tx-hang"), "空回滚应返回成功以便协调器结束");
        check(!hangGuard.tryReserve("tx-hang", 40), "防悬挂：空回滚后迟到的 Try 必须被拒绝");
        check(hangGuard.available == 100 && hangGuard.frozen == 0, "余额不得被悬挂冻结");

        // 4) Saga 正向成功
        Map<String, Integer> state = new LinkedHashMap<>();
        state.put("stock", 10);
        state.put("balance", 100);
        state.put("coupon", 1);
        SagaOrchestrator okSaga = new SagaOrchestrator()
                .add("deduct-stock", () -> { state.merge("stock", -2, Integer::sum); return true; },
                        () -> state.merge("stock", 2, Integer::sum))
                .add("deduct-balance", () -> { state.merge("balance", -50, Integer::sum); return true; },
                        () -> state.merge("balance", 50, Integer::sum))
                .add("use-coupon", () -> { state.merge("coupon", -1, Integer::sum); return true; },
                        () -> state.merge("coupon", 1, Integer::sum));
        check(okSaga.execute(), "Saga 全成功");
        check(state.get("stock") == 8 && state.get("balance") == 50 && state.get("coupon") == 0, "正向结果错误");

        // 5) Saga 第 3 步失败：按逆序补偿前两步（先补偿余额，再补偿库存）
        SagaOrchestrator failSaga = new SagaOrchestrator()
                .add("deduct-stock", () -> { state.merge("stock", -2, Integer::sum); return true; },
                        () -> state.merge("stock", 2, Integer::sum))
                .add("deduct-balance", () -> { state.merge("balance", -30, Integer::sum); return true; },
                        () -> state.merge("balance", 30, Integer::sum))
                .add("use-coupon", () -> false, () -> { /* 第 3 步失败不入已成功列表 */ });
        check(!failSaga.execute(), "第 3 步失败应返回 false");
        check(state.get("stock") == 8 && state.get("balance") == 50, "补偿后库存与余额应恢复到执行前: " + state);
        check(failSaga.trace.equals(List.of("do:deduct-stock", "do:deduct-balance", "do:use-coupon",
                "compensate:deduct-balance", "compensate:deduct-stock")), "应按逆序补偿: " + failSaga.trace);

        System.out.println("PASS DistributedTransactionDemo: TCC try/confirm/cancel, empty rollback, hang guard, Saga reverse compensation");
    }
}
