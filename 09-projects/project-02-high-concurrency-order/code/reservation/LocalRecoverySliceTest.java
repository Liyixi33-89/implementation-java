package reservation;

import reservation.ReservationModels.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;

/**
 * 项目二本地预扣恢复切片的可运行验收（对应 04-testing/failure-test.md 矩阵）。
 * 使用临时目录 + JDK FileChannel，关闭重开后验证五条时序与损坏拒绝；不连接 Redis/DB/MQ。
 */
public final class LocalRecoverySliceTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path tempRoot = Files.createTempDirectory("p2-recovery-slice-");
        try {
            normalFlow(tempRoot.resolve("normal"));
            crashAfterInit(tempRoot.resolve("after-init"));
            crashAfterDispatched(tempRoot.resolve("after-dispatched"));
            crashAfterReceipt(tempRoot.resolve("after-receipt"));
            terminalWithoutReceipt(tempRoot.resolve("terminal-no-receipt"));
            corruptLogs(tempRoot.resolve("corrupt"));
            epochMismatch(tempRoot.resolve("epoch"));
            missingFileNotCreated(tempRoot.resolve("missing"));
        } finally {
            Files.walk(tempRoot).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
        System.out.println("PASS reservation.LocalRecoverySliceTest: normal, replay, conflict, crash recovery, freeze, corruption, epoch");
    }

    private static void normalFlow(Path dir) {
        DualLogStore store = DualLogStore.create(dir, "init-1", 7L, "sku-hot", 10);
        ReservationCoordinator coordinator = new ReservationCoordinator(store, FaultPoint.NONE);

        Outcome first = coordinator.reserve("u1", "r1", "sku-hot", 3);
        check(first.status() == Status.RESERVED && first.availableAfter() == 7, "首次预扣应成功且余量为 7: " + first);

        Outcome replay = coordinator.reserve("u1", "r1", "sku-hot", 3);
        check(replay.status() == Status.RESERVED && replay.replayed() && replay.availableAfter() == 7,
                "同键同参应重放原结果且不重复扣减: " + replay);

        Outcome conflict = coordinator.reserve("u1", "r1", "sku-hot", 4);
        check(conflict.status() == Status.CONFLICT, "同键异参应 CONFLICT: " + conflict);

        Outcome otherUser = coordinator.reserve("u2", "r1", "sku-hot", 2);
        check(otherUser.status() == Status.RESERVED && otherUser.availableAfter() == 5,
                "另一用户同请求号是不同请求: " + otherUser);

        Outcome invalidQty = coordinator.reserve("u3", "r9", "sku-hot", 0);
        check(invalidQty.status() == Status.INVALID, "非法数量应拒绝: " + invalidQty);

        Outcome soldOut = coordinator.reserve("u4", "r4", "sku-hot", 6);
        check(soldOut.status() == Status.SOLD_OUT && soldOut.availableAfter() == 5,
                "余量不足应 SOLD_OUT 且不改库存: " + soldOut);

        Outcome soldOutReplay = coordinator.reserve("u4", "r4", "sku-hot", 6);
        check(soldOutReplay.status() == Status.SOLD_OUT && soldOutReplay.replayed() && soldOutReplay.availableAfter() == 5,
                "缺货回执重放仍缺货: " + soldOutReplay);

        // 重开后事实一致
        ReservationCoordinator reopened = ReservationCoordinator.open(dir, "init-1", 7L);
        check(reopened.store().available() == 5, "重开后库存推导应一致: " + reopened.store().available());
        Outcome afterReopen = reopened.reserve("u1", "r1", "sku-hot", 3);
        check(afterReopen.status() == Status.RESERVED && afterReopen.replayed(), "重开后重放应仍返回原结果");
        check(reopened.store().available() == 5, "重放不得重复扣减");
    }

    private static void crashAfterInit(Path dir) {
        DualLogStore store = DualLogStore.create(dir, "init-2", 1L, "sku-a", 10);
        ReservationCoordinator crashed = new ReservationCoordinator(store, FaultPoint.AFTER_INIT);
        boolean crashedFlag = false;
        try {
            crashed.reserve("u1", "r1", "sku-a", 2);
        } catch (SimulatedCrashException expected) {
            crashedFlag = true;
        }
        check(crashedFlag, "应模拟 INIT 后中断");

        // 仅 INIT：同键异参冲突；同参可继续并只扣一次
        ReservationCoordinator reopened = ReservationCoordinator.open(dir, "init-2", 1L);
        Outcome conflict = reopened.reserve("u1", "r1", "sku-a", 5);
        check(conflict.status() == Status.CONFLICT, "INIT 后同键异参应冲突: " + conflict);
        Outcome continued = reopened.reserve("u1", "r1", "sku-a", 2);
        check(continued.status() == Status.RESERVED && continued.availableAfter() == 8,
                "INIT 后同参应可继续且只扣一次: " + continued);
        Outcome again = reopened.reserve("u1", "r1", "sku-a", 2);
        check(again.status() == Status.RESERVED && again.availableAfter() == 8, "再次重放不得二次扣减");

        // 再次重开：只存在一条回执、一次扣减
        ReservationCoordinator reopenedAgain = ReservationCoordinator.open(dir, "init-2", 1L);
        check(reopenedAgain.store().available() == 8, "只应产生一条回执并扣减一次: " + reopenedAgain.store().available());
    }

    private static void crashAfterDispatched(Path dir) {
        DualLogStore store = DualLogStore.create(dir, "init-3", 1L, "sku-b", 10);
        ReservationCoordinator crashed = new ReservationCoordinator(store, FaultPoint.AFTER_DISPATCHED);
        boolean crashedFlag = false;
        try {
            crashed.reserve("u1", "r1", "sku-b", 4);
        } catch (SimulatedCrashException expected) {
            crashedFlag = true;
        }
        check(crashedFlag, "应模拟 DISPATCHED 后中断");

        // DISPATCHED 无回执：UNKNOWN，不猜失败、不扣减、不回补
        ReservationCoordinator reopened = ReservationCoordinator.open(dir, "init-3", 1L);
        check(reopened.store().frozen(), "DISPATCHED 无回执应暂停新增预扣");
        Outcome sameKey = reopened.reserve("u1", "r1", "sku-b", 4);
        check(sameKey.status() == Status.UNKNOWN, "派发后无回执应是 UNKNOWN 而非失败: " + sameKey);
        check(reopened.store().available() == 10, "UNKNOWN 不得扣减也不得回补");

        Outcome newKey = reopened.reserve("u2", "r2", "sku-b", 1);
        check(newKey.status() == Status.INVALID || newKey.status() == Status.FROZEN,
                "未知状态下新预扣应被冻结: " + newKey);
        check(newKey.status() == Status.FROZEN, "新预扣应返回 FROZEN: " + newKey);
        check(reopened.store().available() == 10, "冻结期间库存不得变化");

        // recover() 没有证据不猜测：仍为 UNKNOWN，冻结保持
        check(reopened.recover() == 0, "无回执不应补写终态");
        check(reopened.store().frozen(), "冻结应保持");
    }

    private static void crashAfterReceipt(Path dir) {
        DualLogStore store = DualLogStore.create(dir, "init-4", 1L, "sku-c", 10);
        ReservationCoordinator crashed = new ReservationCoordinator(store, FaultPoint.AFTER_RECEIPT);
        boolean crashedFlag = false;
        try {
            crashed.reserve("u1", "r1", "sku-c", 4);
        } catch (SimulatedCrashException expected) {
            crashedFlag = true;
        }
        check(crashedFlag, "应模拟回执后中断");

        // 回执已追加、终态未写：库存已由回执推导扣减 4
        ReservationCoordinator reopened = ReservationCoordinator.open(dir, "init-4", 1L);
        check(reopened.store().available() == 6, "成功回执应已扣减 4: " + reopened.store().available());
        check(reopened.store().request("u1", "r1").kind() == RequestKind.DISPATCHED,
                "中断后请求日志应停在 DISPATCHED");

        // 恢复：只补写终态，不重复扣减
        int finalized = reopened.recover();
        check(finalized == 1, "应补写 1 条终态: " + finalized);
        check(reopened.store().request("u1", "r1").kind() == RequestKind.RESERVED, "应补写 RESERVED 终态");
        check(reopened.store().available() == 6, "补终态不得重复扣减");
        check(!reopened.store().frozen(), "恢复后应解除冻结");

        Outcome replay = reopened.reserve("u1", "r1", "sku-c", 4);
        check(replay.status() == Status.RESERVED && replay.replayed() && replay.availableAfter() == 6,
                "恢复后重放应直接返回原结果: " + replay);

        // 再次重开：终态与回执一致，recover 无操作
        ReservationCoordinator reopenedAgain = ReservationCoordinator.open(dir, "init-4", 1L);
        check(reopenedAgain.recover() == 0 && reopenedAgain.store().available() == 6, "已收敛后 recover 应为空操作");
    }

    private static void terminalWithoutReceipt(Path dir) {
        DualLogStore store = DualLogStore.create(dir, "init-5", 1L, "sku-d", 10);
        store.appendRequest(RequestKind.INIT, "u1", "r1", "sku-d", 2);
        store.appendRequest(RequestKind.RESERVED, "u1", "r1", "sku-d", 2); // 手工制造终态无回执
        boolean rejected = false;
        try {
            DualLogStore.open(dir, "init-5", 1L);
        } catch (LogIntegrityException expected) {
            rejected = true;
        }
        check(rejected, "请求已结束但找不到对应回执应拒绝启动");
    }

    private static void corruptLogs(Path dir) throws IOException {
        DualLogStore store = DualLogStore.create(dir, "init-6", 1L, "sku-e", 10);
        ReservationCoordinator coordinator = new ReservationCoordinator(store, FaultPoint.NONE);
        coordinator.reserve("u1", "r1", "sku-e", 1);

        // 1) 末尾记录截断（无换行）
        Path receiptFile = dir.resolve(DualLogStore.RECEIPT_LOG);
        String original = Files.readString(receiptFile, StandardCharsets.UTF_8);
        Files.writeString(receiptFile, original.substring(0, original.length() - 3), StandardCharsets.UTF_8);
        check(openFails(dir, "init-6", 1L), "末尾记录截断应拒绝启动");

        // 2) 校验和不匹配（篡改记录内容）
        Files.writeString(receiptFile, original, StandardCharsets.UTF_8);
        String tampered = original.replace("|RESERVED|", "|SOLD_OUT|");
        check(!tampered.equals(original), "测试样本应可篡改");
        Files.writeString(receiptFile, tampered, StandardCharsets.UTF_8);
        check(openFails(dir, "init-6", 1L), "校验和不匹配应拒绝启动");

        // 3) 恢复正常后可以打开
        Files.writeString(receiptFile, original, StandardCharsets.UTF_8);
        check(!openFails(dir, "init-6", 1L), "恢复原始日志后应可启动");
    }

    private static void epochMismatch(Path dir) {
        DualLogStore store = DualLogStore.create(dir, "init-7", 2L, "sku-f", 10);
        ReservationCoordinator coordinator = new ReservationCoordinator(store, FaultPoint.NONE);
        coordinator.reserve("u1", "r1", "sku-f", 1);
        check(openFails(dir, "init-7", 1L), "epoch 不匹配应拒绝启动");
        check(!openFails(dir, "init-7", 2L), "匹配 epoch 应可启动");
    }

    private static void missingFileNotCreated(Path dir) throws IOException {
        Files.createDirectories(dir);
        boolean rejected = false;
        try {
            DualLogStore.open(dir, "init-8", 1L);
        } catch (LogIntegrityException expected) {
            rejected = true;
        }
        check(rejected, "缺失日志应拒绝启动");
        check(!Files.exists(dir.resolve(DualLogStore.REQUEST_LOG)) && !Files.exists(dir.resolve(DualLogStore.RECEIPT_LOG)),
                "打开既有目录时不得创建缺失日志文件");
        // 目录非空（但有无关文件）也不应覆盖
        Path other = dir.resolve("other.txt");
        Files.writeString(other, "x", StandardCharsets.UTF_8);
        boolean rejectedAgain = false;
        try {
            DualLogStore.create(dir, "init-9", 1L, "sku-g", 1);
        } catch (RuntimeException expected) {
            rejectedAgain = true;
        }
        check(rejectedAgain, "已存在日志目录时不应覆盖初始化");
    }

    private static boolean openFails(Path dir, String initId, long epoch) {
        try {
            DualLogStore.open(dir, initId, epoch);
            return false;
        } catch (LogIntegrityException expected) {
            return true;
        }
    }
}
