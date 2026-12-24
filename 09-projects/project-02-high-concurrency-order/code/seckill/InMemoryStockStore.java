package seckill;

import seckill.SeckillModels.StockStore;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 内存版 Redis 预扣适配器：与 docs/03 §3.6 Lua 脚本语义逐条对应，
 * 用于默认门禁（无外部依赖）与确定性测试；真实 Redis 走 RespStockStore。
 */
public final class InMemoryStockStore implements StockStore {
    private final Map<String, Long> stock = new HashMap<>();
    private final Map<String, Long> epochs = new HashMap<>();
    private final Map<String, String> receipts = new HashMap<>();
    private final Map<String, Long> receiptExpireAt = new HashMap<>();
    final Set<String> operations = new HashSet<>();

    public synchronized long reserve(String stockKey, String receiptKey, String reservationNo, long activityId,
                                     long epoch, int quantity, long nowMs) {
        operations.add("reserve");
        expireReceipts(nowMs);
        if (receipts.containsKey(receiptKey)) return 2;                        // 幂等已处理
        long currentEpoch = epochs.getOrDefault(MockKeys.epochKeyOf(stockKey), 0L);
        if (currentEpoch != epoch) return -3;                                  // epoch 不匹配
        Long current = stock.get(stockKey);
        if (current == null || current < 0) return -2;                         // 活动未初始化
        if (current < quantity) return -1;                                     // 库存不足
        long after = current - quantity;
        stock.put(stockKey, after);
        receipts.put(receiptKey, reservationNo + ":" + quantity + ":" + epoch);
        receiptExpireAt.put(receiptKey, nowMs + 86_400_000L);
        return after;
    }

    public synchronized long release(String stockKey, String releaseReceiptKey, String orderNo, int quantity, long nowMs) {
        operations.add("release");
        expireReceipts(nowMs);
        if (receipts.containsKey(releaseReceiptKey)) return 0;                 // 已归还，幂等
        Long current = stock.get(stockKey);
        if (current == null) return 0;
        stock.put(stockKey, current + quantity);
        receipts.put(releaseReceiptKey, String.valueOf(quantity));
        receiptExpireAt.put(releaseReceiptKey, nowMs + 86_400_000L);
        return 1;
    }

    public synchronized Long available(String stockKey) {
        return stock.get(stockKey);
    }

    public synchronized long epoch(String epochKey) {
        return epochs.getOrDefault(epochKey, 0L);
    }

    public synchronized void setEpoch(String epochKey, long epoch) {
        epochs.put(epochKey, epoch);
    }

    public synchronized void setAvailable(String stockKey, int available) {
        stock.put(stockKey, (long) available);
    }

    public synchronized boolean hasReceipt(String receiptKey) {
        return receipts.containsKey(receiptKey);
    }

    public synchronized void deleteReceipt(String receiptKey) {
        receipts.remove(receiptKey);
        receiptExpireAt.remove(receiptKey);
    }

    private void expireReceipts(long nowMs) {
        receiptExpireAt.entrySet().removeIf(e -> {
            if (e.getValue() <= nowMs) { receipts.remove(e.getKey()); return true; }
            return false;
        });
    }

    /** 从 stockKey 推导所属活动的 epoch key：seckill:{id}:stock → seckill:{id}:epoch。 */
    static final class MockKeys {
        static String epochKeyOf(String stockKey) {
            if (stockKey.endsWith(":stock")) return stockKey.substring(0, stockKey.length() - ":stock".length()) + ":epoch";
            return stockKey + ":epoch";
        }
    }

    public static void main(String[] args) {
        InMemoryStockStore store = new InMemoryStockStore();
        store.setEpoch("seckill:1:epoch", 0L);
        store.setAvailable("seckill:1:stock", 5);
        if (store.reserve("seckill:1:stock", "rcpt:r1", "r1", 1L, 0L, 2, 0) != 3) throw new AssertionError("预扣应剩 3");
        if (store.reserve("seckill:1:stock", "rcpt:r1", "r1", 1L, 0L, 2, 0) != 2) throw new AssertionError("重复应返回 2");
        if (store.available("seckill:1:stock") != 3) throw new AssertionError("重复不得再扣");
        if (store.reserve("seckill:1:stock", "rcpt:r2", "r2", 1L, 0L, 4, 0) != -1) throw new AssertionError("库存不足应 -1");
        if (store.reserve("seckill:1:stock", "rcpt:r3", "r3", 1L, 9L, 1, 0) != -3) throw new AssertionError("epoch 不匹配应 -3");
        if (store.reserve("seckill:404:stock", "rcpt:r4", "r4", 1L, 0L, 1, 0) != -2) throw new AssertionError("未初始化应 -2");
        if (store.release("seckill:1:stock", "rel:o1", "o1", 2, 0) != 1) throw new AssertionError("首次归还应 1");
        if (store.release("seckill:1:stock", "rel:o1", "o1", 2, 0) != 0) throw new AssertionError("重复归还应 0");
        if (store.available("seckill:1:stock") != 5) throw new AssertionError("归还后应回到 5");
        System.out.println("PASS seckill.InMemoryStockStore: lua-equivalent reserve/release codes and idempotency");
    }
}
