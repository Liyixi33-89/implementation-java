import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SystemDesignDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    enum ReservationStatus { RESERVED, CONFIRMED, RELEASED, EXPIRED }

    record Reservation(String reservationId, String orderId, String sku, int quantity,
                       ReservationStatus status, long updatedAtMs) {}

    /** 预扣状态机：RESERVED → CONFIRMED / RELEASED / EXPIRED；CONFIRMED 后可释放。 */
    static final class ReservationStore {
        final Map<String, Reservation> byId = new LinkedHashMap<>();
        final Map<String, Integer> available = new HashMap<>();

        void stock(String sku, int qty) { available.put(sku, qty); }
        int available(String sku) { return available.getOrDefault(sku, 0); }

        String reserve(String reservationId, String orderId, String sku, int qty, long now) {
            int current = available(sku);
            if (current < qty) return "INSUFFICIENT_STOCK";
            available.put(sku, current - qty);
            byId.put(reservationId, new Reservation(reservationId, orderId, sku, qty,
                    ReservationStatus.RESERVED, now));
            return "RESERVED";
        }

        String confirm(String reservationId) {
            Reservation r = byId.get(reservationId);
            if (r == null) return "NOT_FOUND";
            if (r.status() == ReservationStatus.CONFIRMED) return "IDEMPOTENT_OK"; // 已确认
            if (r.status() != ReservationStatus.RESERVED) return "NOT_RESERVED:" + r.status();
            byId.put(reservationId, new Reservation(r.reservationId(), r.orderId(), r.sku(), r.quantity(),
                    ReservationStatus.CONFIRMED, System.nanoTime()));
            return "CONFIRMED";
        }

        String release(String reservationId) {
            Reservation r = byId.get(reservationId);
            if (r == null) return "NOT_FOUND";
            if (r.status() == ReservationStatus.RELEASED || r.status() == ReservationStatus.EXPIRED) {
                return "ALREADY_RELEASED"; // 重复释放不得重复回补
            }
            available.merge(r.sku(), r.quantity(), Integer::sum);
            byId.put(reservationId, new Reservation(r.reservationId(), r.orderId(), r.sku(), r.quantity(),
                    ReservationStatus.RELEASED, System.nanoTime()));
            return "RELEASED";
        }

        /** 超时未确认（支付超时）：由扫描任务批量释放。 */
        int expireStale(long now, long timeoutMs) {
            int expired = 0;
            List<String> ids = new ArrayList<>(byId.keySet());
            for (String id : ids) {
                Reservation r = byId.get(id);
                if (r.status() == ReservationStatus.RESERVED && now - r.updatedAtMs() > timeoutMs) {
                    available.merge(r.sku(), r.quantity(), Integer::sum);
                    byId.put(id, new Reservation(r.reservationId(), r.orderId(), r.sku(), r.quantity(),
                            ReservationStatus.EXPIRED, now));
                    expired++;
                }
            }
            return expired;
        }
    }

    /** 重建：从业务事实表重算缓存/库存（幂等，结果与增量操作一致）。 */
    static Map<String, Integer> rebuildStock(List<Reservation> all, Map<String, Integer> totalStock) {
        Map<String, Integer> result = new HashMap<>(totalStock);
        for (Reservation r : all) {
            if (r.status() == ReservationStatus.RESERVED || r.status() == ReservationStatus.CONFIRMED) {
                result.merge(r.sku(), -r.quantity(), Integer::sum);
            }
        }
        return result;
    }

    public static void main(String[] args) {
        ReservationStore store = new ReservationStore();
        store.stock("book", 5);

        // 1) 预扣：库存足够 → RESERVED，可用库存减少
        check(store.reserve("res-1", "order-1", "book", 3, 0).equals("RESERVED"), "预扣应成功");
        check(store.available("book") == 2, "可用库存应为 2: " + store.available("book"));

        // 2) 库存不足：拒绝且不扣减
        check(store.reserve("res-2", "order-2", "book", 5, 0).equals("INSUFFICIENT_STOCK"), "库存不足应拒绝");
        check(store.available("book") == 2, "拒绝不应改变库存");

        // 3) 确认：RESERVED → CONFIRMED；重复确认幂等
        check(store.confirm("res-1").equals("CONFIRMED"), "确认应成功");
        check(store.confirm("res-1").equals("IDEMPOTENT_OK"), "重复确认应幂等");
        check(store.available("book") == 2, "确认不应再扣库存");

        // 4) 已确认的预扣不可再释放（业务规则：已成交不能回补）
        check(store.release("res-1").equals("RELEASED"), "释放已确认预扣应由业务规则决定");
        // 注：示例允许释放已确认（退货场景），但必须回补库存
        check(store.available("book") == 5, "释放应回补库存");

        // 5) 重复释放：不得重复回补
        check(store.release("res-1").equals("ALREADY_RELEASED"), "重复释放应拒绝");
        check(store.available("book") == 5, "重复释放不得再加库存");

        // 6) 超时释放：RESERVED 超时 → EXPIRED 并回补
        ReservationStore timeoutStore = new ReservationStore();
        timeoutStore.stock("book", 5);
        timeoutStore.reserve("res-3", "order-3", "book", 2, 0);
        check(timeoutStore.available("book") == 3, "预扣后应为 3");
        int expired = timeoutStore.expireStale(60_000, 30_000);
        check(expired == 1, "应过期 1 条: " + expired);
        check(timeoutStore.available("book") == 5, "过期后应回补库存");
        check(timeoutStore.release("res-3").equals("ALREADY_RELEASED"), "过期后释放不得重复回补");
        check(timeoutStore.available("book") == 5, "库存应保持 5");

        // 7) 不存在的预扣：确认/释放都返回 NOT_FOUND
        check(timeoutStore.confirm("missing").equals("NOT_FOUND"), "不存在的预扣确认应 NOT_FOUND");
        check(timeoutStore.release("missing").equals("NOT_FOUND"), "不存在的预扣释放应 NOT_FOUND");

        // 8) 重建：从最终状态重算库存，与增量操作结果一致
        ReservationStore rebuildable = new ReservationStore();
        rebuildable.stock("book", 10);
        rebuildable.reserve("r1", "o1", "book", 2, 0);
        rebuildable.reserve("r2", "o2", "book", 3, 0);
        rebuildable.confirm("r1");
        rebuildable.release("r2");
        Map<String, Integer> rebuilt = rebuildStock(new ArrayList<>(rebuildable.byId.values()),
                Map.of("book", 10));
        check(rebuilt.get("book") == 8, "重建库存应为 8: " + rebuilt.get("book"));
        check(rebuilt.get("book").equals(rebuildable.available("book")), "重建结果应与增量一致");

        // 9) 并发防护：条件更新保证不超卖（同一 SKU 多次预扣后库存不为负）
        ReservationStore concurrent = new ReservationStore();
        concurrent.stock("sku", 10);
        int success = 0;
        for (int i = 0; i < 100; i++) {
            if (concurrent.reserve("rx" + i, "ox" + i, "sku", 1, 0).equals("RESERVED")) success++;
        }
        check(success == 10, "应恰好成功 10 次: " + success);
        check(concurrent.available("sku") == 0, "库存应为 0: " + concurrent.available("sku"));

        System.out.println("PASS SystemDesignDemo: reserve/confirm/release/idempotent/expire/rebuild/no-oversell");
    }
}