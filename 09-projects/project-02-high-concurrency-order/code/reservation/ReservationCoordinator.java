package reservation;

import reservation.ReservationModels.*;

import java.nio.file.Path;

/**
 * 本地预扣恢复切片的协调者：实现 local-reservation-recovery.md 的五条时序。
 *
 * 正常：INIT → DISPATCHED → 回执 → 终态(RESERVED/SOLD_OUT) → 返回结果
 * 重复：同键同参返回原结果；同键异参 CONFLICT
 * 超时/中断：DISPATCHED 无回执 → UNKNOWN，并暂停新增预扣（FROZEN）
 * 恢复：仅 INIT 可继续；DISPATCHED+回执 只补终态；终态与回执不一致拒绝启动
 * 补偿：本切片不自动回补
 */
public final class ReservationCoordinator {
    private final DualLogStore store;
    private final FaultPoint fault;
    private volatile long simulatedNowMs = 0;

    public ReservationCoordinator(DualLogStore store, FaultPoint fault) {
        this.store = store;
        this.fault = fault == null ? FaultPoint.NONE : fault;
    }

    public DualLogStore store() { return store; }

    /** 入口：用户提交预扣请求。 */
    public Outcome reserve(String userId, String requestId, String sku, int quantity) {
        if (isBlank(userId) || isBlank(requestId)) {
            return outcome(Status.INVALID, userId, requestId, sku, quantity, false, store.available());
        }
        if (!store.sku().equals(sku)) {
            return outcome(Status.INVALID, userId, requestId, sku, quantity, false, store.available());
        }
        if (quantity <= 0) {
            return outcome(Status.INVALID, userId, requestId, sku, quantity, false, store.available());
        }

        RequestRecord existing = store.request(userId, requestId);
        if (existing != null) {
            return replayExisting(existing, sku, quantity);
        }
        if (store.frozen()) {
            return outcome(Status.FROZEN, userId, requestId, sku, quantity, false, store.available());
        }

        // 1) INIT 先落盘
        store.appendRequest(RequestKind.INIT, userId, requestId, sku, quantity);
        if (fault == FaultPoint.AFTER_INIT) throw new SimulatedCrashException("crash after INIT");
        return dispatchAndFinalize(userId, requestId, sku, quantity);
    }

    /** 处理同键重复请求：同参按状态重放/补终态，异参冲突。 */
    private Outcome replayExisting(RequestRecord existing, String sku, int quantity) {
        if (!existing.sku().equals(sku) || existing.quantity() != quantity) {
            return outcome(Status.CONFLICT, existing.userId(), existing.requestId(), sku, quantity, true, store.available());
        }
        return switch (existing.kind()) {
            case INIT -> {
                if (store.frozen()) {
                    yield outcome(Status.FROZEN, existing.userId(), existing.requestId(), sku, quantity, true, store.available());
                }
                yield dispatchAndFinalize(existing.userId(), existing.requestId(), sku, quantity);
            }
            case DISPATCHED -> {
                ReceiptRecord receipt = store.receipt(existing.userId(), existing.requestId());
                if (receipt == null) {
                    yield outcome(Status.UNKNOWN, existing.userId(), existing.requestId(), sku, quantity, true, store.available());
                }
                yield finalizeFromReceipt(existing.userId(), existing.requestId(), sku, quantity, receipt, true);
            }
            case RESERVED -> outcome(Status.RESERVED, existing.userId(), existing.requestId(), sku, quantity, true, store.available());
            case SOLD_OUT -> outcome(Status.SOLD_OUT, existing.userId(), existing.requestId(), sku, quantity, true, store.available());
        };
    }

    private Outcome dispatchAndFinalize(String userId, String requestId, String sku, int quantity) {
        // 2) 调用库存前先落 DISPATCHED（允许保守把派发前中断也视为未知）
        store.appendRequest(RequestKind.DISPATCHED, userId, requestId, sku, quantity);
        if (fault == FaultPoint.AFTER_DISPATCHED) throw new SimulatedCrashException("crash after DISPATCHED");

        // 3) 模拟库存适配器：按当前余量生成决定并写回执
        Decision decision = store.available() >= quantity ? Decision.RESERVED : Decision.SOLD_OUT;
        ReceiptRecord receipt = store.appendReceipt(userId, requestId, sku, quantity, decision);
        if (fault == FaultPoint.AFTER_RECEIPT) throw new SimulatedCrashException("crash after receipt");

        // 4) 根据回执写终态并返回
        return finalizeFromReceipt(userId, requestId, sku, quantity, receipt, false);
    }

    private Outcome finalizeFromReceipt(String userId, String requestId, String sku, int quantity,
                                        ReceiptRecord receipt, boolean replayed) {
        RequestRecord current = store.request(userId, requestId);
        if (current == null || (current.kind() != RequestKind.RESERVED && current.kind() != RequestKind.SOLD_OUT)) {
            RequestKind terminal = receipt.decision() == Decision.RESERVED ? RequestKind.RESERVED : RequestKind.SOLD_OUT;
            store.appendRequest(terminal, userId, requestId, sku, quantity);
            store.markResolved(userId, requestId);
        }
        Status status = receipt.decision() == Decision.RESERVED ? Status.RESERVED : Status.SOLD_OUT;
        return outcome(status, userId, requestId, sku, quantity, replayed, store.available());
    }

    /** 启动恢复：重开日志时已由 open() 完成一致性校验；这里处理 DISPATCHED+回执 的补终态。 */
    public int recover() {
        int finalized = 0;
        for (String key : java.util.List.copyOf(store.unknownKeys())) {
            String[] parts = key.split("\u0000", 2);
            ReceiptRecord receipt = store.receipt(parts[0], parts[1]);
            if (receipt == null) continue; // 仍为 UNKNOWN，保持冻结，不猜失败也不回补
            RequestRecord req = store.request(parts[0], parts[1]);
            finalizeFromReceipt(parts[0], parts[1], req.sku(), req.quantity(), receipt, false);
            finalized++;
        }
        // 回执已落盘但终态未写（重启时 unknownKeys 已被移除）：只补写终态，不重复扣减
        for (String key : store.pendingTerminalKeys()) {
            String[] parts = key.split("\u0000", 2);
            ReceiptRecord receipt = store.receipt(parts[0], parts[1]);
            if (receipt == null) continue;
            RequestRecord req = store.request(parts[0], parts[1]);
            finalizeFromReceipt(parts[0], parts[1], req.sku(), req.quantity(), receipt, false);
            finalized++;
        }
        return finalized;
    }

    /** 仅查询：不写日志，反映当前事实。 */
    public Outcome query(String userId, String requestId, String sku, int quantity) {
        RequestRecord existing = store.request(userId, requestId);
        if (existing == null) {
            return outcome(Status.INVALID, userId, requestId, sku, quantity, false, store.available());
        }
        if (!existing.sku().equals(sku) || existing.quantity() != quantity) {
            return outcome(Status.CONFLICT, userId, requestId, sku, quantity, false, store.available());
        }
        Status status = switch (existing.kind()) {
            case INIT -> Status.UNKNOWN; // 已初始化但未派发/未终态
            case DISPATCHED -> store.receipt(userId, requestId) == null ? Status.UNKNOWN
                    : (store.receipt(userId, requestId).decision() == Decision.RESERVED ? Status.RESERVED : Status.SOLD_OUT);
            case RESERVED -> Status.RESERVED;
            case SOLD_OUT -> Status.SOLD_OUT;
        };
        return outcome(status, userId, requestId, sku, quantity, true, store.available());
    }

    private static Outcome outcome(Status status, String userId, String requestId, String sku, int quantity,
                                   boolean replayed, int availableAfter) {
        return new Outcome(status, userId, requestId, sku, quantity, replayed, availableAfter);
    }

    private static boolean isBlank(String value) { return value == null || value.isBlank(); }

    /** 便捷打开入口（外部调用方常用）。 */
    public static ReservationCoordinator open(Path dir, String initId, long epoch) {
        return new ReservationCoordinator(DualLogStore.open(dir, initId, epoch), FaultPoint.NONE);
    }

    public static void main(String[] args) throws java.io.IOException {
        Path dir = java.nio.file.Files.createTempDirectory("p2-coordinator-");
        try {
            DualLogStore store = DualLogStore.create(dir.resolve("data"), "init-main", 3L, "sku-main", 4);
            ReservationCoordinator coordinator = new ReservationCoordinator(store, FaultPoint.NONE);
            Outcome ok = coordinator.reserve("u1", "r1", "sku-main", 3);
            if (ok.status() != Status.RESERVED || ok.availableAfter() != 1) {
                throw new AssertionError("正常预扣失败: " + ok);
            }
            Outcome again = coordinator.reserve("u1", "r1", "sku-main", 3);
            if (again.status() != Status.RESERVED || !again.replayed() || again.availableAfter() != 1) {
                throw new AssertionError("重放应返回原结果且不重复扣减: " + again);
            }
            Outcome conflict = coordinator.reserve("u1", "r1", "sku-main", 2);
            if (conflict.status() != Status.CONFLICT) throw new AssertionError("同键异参应冲突: " + conflict);
            Outcome out = coordinator.reserve("u2", "r2", "sku-main", 2);
            if (out.status() != Status.SOLD_OUT || out.availableAfter() != 1) {
                throw new AssertionError("余量不足应缺货且不改库存: " + out);
            }
            System.out.println("PASS reservation.ReservationCoordinator: reserve, replay, conflict, sold-out");
        } finally {
            java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        }
    }
}
