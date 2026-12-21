import java.util.ArrayList;
import java.util.List;

public final class MvccDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** Undo 日志中的版本：每次修改都会追加一个版本（trxId 越大越新）。 */
    record Version(long trxId, String value) {}

    /** 一行数据的版本链（按 trxId 升序）。 */
    static final class Row {
        final String id;
        final List<Version> chain = new ArrayList<>();

        Row(String id, String value) { this.id = id; chain.add(new Version(0, value)); }

        Version latest() { return chain.get(chain.size() - 1); }

        void update(long trxId, String value) {
            if (trxId <= latest().trxId()) throw new IllegalArgumentException("trxId must increase");
            chain.add(new Version(trxId, value));
        }
    }

    /**
     * ReadView：由 minTrxId（活跃事务最小 id）、maxTrxId（下一个将分配的 id）、
     * activeTrxIds（创建视图时仍活跃的事务）构成。
     */
    record ReadView(long minTrxId, long maxTrxId, List<Long> activeTrxIds) {
        /** 版本对当前事务是否可见（标准 MVCC 可见性判断）。 */
        boolean visible(Version version) {
            long trx = version.trxId();
            if (trx == 0) return true;                 // 初始版本
            if (trx >= maxTrxId) return false;         // 视图创建后才开启的事务
            if (trx < minTrxId) return true;           // 已提交的旧事务
            return !activeTrxIds.contains(trx);        // 在 min..max 之间且已提交
        }
    }

    /** 沿版本链从最新往前找，返回第一个对视图可见的版本。 */
    static Version read(Row row, ReadView view) {
        for (int i = row.chain.size() - 1; i >= 0; i--) {
            if (view.visible(row.chain.get(i))) return row.chain.get(i);
        }
        return null;
    }

    public static void main(String[] args) {
        Row row = new Row("id=1", "v0");

        // 事务 1 修改并提交
        row.update(1, "v1");
        // 事务 2 修改但尚未提交
        row.update(2, "v2");

        // 事务 A 的 ReadView：活跃事务是 2（min=2, max=3），看不到未提交的 v2，应读到 v1
        ReadView viewA = new ReadView(2, 3, List.of(2L));
        check(read(row, viewA).value().equals("v1"), "应读到已提交的 v1 而不是未提交的 v2: " + read(row, viewA));

        // 事务 3 在 A 建立视图之后开启并提交
        row.update(3, "v3");
        check(read(row, viewA).value().equals("v1"), "视图建立后的事务对 A 不可见: " + read(row, viewA));

        // 事务 2 提交后，新事务 B 的 ReadView（活跃为空，min=4, max=4）能看到 v3
        ReadView viewB = new ReadView(4, 4, List.of());
        check(read(row, viewB).value().equals("v3"), "新视图应读到最新已提交 v3: " + read(row, viewB));

        // 可重复读：同一事务一直用同一个 ReadView，即使有新提交也不变
        check(read(row, viewA).value().equals("v1"), "可重复读：旧视图结果不变");

        // 读已提交：每次都新建 ReadView，因此在 2 提交后能看到 v3
        ReadView viewC = new ReadView(4, 4, List.of());
        check(read(row, viewC).value().equals("v3"), "读已提交：新视图可见最新提交");

        // 版本链保留所有历史，回滚可恢复；这里验证链长度与顺序
        check(row.chain.size() == 4, "版本链应保留全部版本");
        check(row.latest().value().equals("v3"), "最新版本应为 v3");
        check(row.chain.get(1).value().equals("v1") && row.chain.get(2).value().equals("v2"), "版本链顺序错误");

        // 回滚模拟：撤销未提交的 v2/v3（简化：截断到 trx1）
        Row rollbackRow = new Row("id=2", "a");
        rollbackRow.update(5, "b");
        while (!rollbackRow.chain.isEmpty() && rollbackRow.latest().trxId() >= 5) {
            rollbackRow.chain.remove(rollbackRow.chain.size() - 1);
        }
        check(rollbackRow.latest().value().equals("a"), "回滚应恢复到修改前版本");
        check(rollbackRow.chain.size() == 1, "回滚应移除未提交版本");

        System.out.println("PASS MvccDemo: version chain, ReadView visibility, repeatable read vs read committed, rollback");
    }
}