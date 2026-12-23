package order.infrastructure;

import order.domain.OrderDomain.*;

import static order.domain.OrderDomain.check;
import static order.domain.OrderDomain.fingerprint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于本地事务锁 + Append-Only WAL 文件的存储适配器：
 * 1) 同一本地事务内原子更新订单、库存、Reservation 归属、库存流水、Outbox 与强审计；
 * 2) 若发生异常或回滚，内存状态不提交且不追加 WAL；
 * 3) 支持从 WAL 文件重放恢复（模拟进程重启不丢数据）。
 */
public final class WalOrderStore implements OrderStorePort {
    private final ReentrantLock txLock = new ReentrantLock();
    private final Path walFile;

    private final Map<String, StockItem> skus = new LinkedHashMap<>();
    private final Map<String, OrderRecord> orders = new LinkedHashMap<>();
    private final Map<String, String> orderByUserRequest = new HashMap<>(); // userId|requestId -> orderNo
    private final Map<String, ReservationRecord> reservationsByOrder = new LinkedHashMap<>();
    private final List<StockLedgerEntry> ledgers = new ArrayList<>();
    private final Map<String, StockLedgerEntry> ledgerUnique = new HashMap<>(); // orderNo|action -> entry
    private final Map<String, IdempotencyRecord> idempotency = new LinkedHashMap<>();
    private final List<OutboxEvent> outbox = new ArrayList<>();
    private final List<AuditLogEntry> audits = new ArrayList<>();
    private final Map<String, String> consumedEvents = new LinkedHashMap<>();
    private long seq;

    public WalOrderStore(Path walFile) {
        this.walFile = walFile;
        if (walFile != null && Files.exists(walFile)) {
            replayFromDisk();
        }
    }

    @Override
    public void seedSku(String sku, int unitPriceCents, int totalStock) {
        txLock.lock();
        try {
            if (skus.containsKey(sku)) return;
            StockItem item = new StockItem(sku, unitPriceCents, totalStock, totalStock, 0, 0);
            skus.put(sku, item);
            appendWal("SEED_SKU", sku, String.valueOf(unitPriceCents), String.valueOf(totalStock));
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public StockItem getSku(String sku) {
        txLock.lock();
        try {
            StockItem item = skus.get(sku);
            if (item == null) throw new BusinessException(ErrorCode.NOT_FOUND, "商品不存在: " + sku);
            return item;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public ClaimDecision claimIdempotency(String userId, String requestId, String fingerprint,
                                           String claimToken, long nowMs, long leaseMs) {
        String key = userId + "|" + requestId;
        txLock.lock();
        try {
            IdempotencyRecord existing = idempotency.get(key);
            if (existing == null) {
                IdempotencyRecord created = new IdempotencyRecord(
                        key, userId, requestId, fingerprint, IdempotencyState.CLAIMED, null, claimToken, nowMs + leaseMs);
                idempotency.put(key, created);
                appendWal("CLAIM_IDEM", key, userId, requestId, fingerprint, claimToken, String.valueOf(nowMs + leaseMs));
                return new ClaimDecision(ClaimOutcome.ACQUIRED, created, null);
            }
            if (!existing.fingerprint().equals(fingerprint)) {
                return new ClaimDecision(ClaimOutcome.CONFLICT, existing, null);
            }
            if (existing.state() == IdempotencyState.SUCCEEDED) {
                OrderRecord order = existing.orderNo() == null ? null : orders.get(existing.orderNo());
                return new ClaimDecision(ClaimOutcome.REPLAY, existing, order);
            }
            if (existing.state() == IdempotencyState.FAILED_RETRYABLE) {
                IdempotencyRecord retried = new IdempotencyRecord(
                        key, userId, requestId, fingerprint, IdempotencyState.CLAIMED, null, claimToken, nowMs + leaseMs);
                idempotency.put(key, retried);
                appendWal("CLAIM_IDEM", key, userId, requestId, fingerprint, claimToken, String.valueOf(nowMs + leaseMs));
                return new ClaimDecision(ClaimOutcome.ACQUIRED, retried, null);
            }
            if (existing.leaseUntilMs() > nowMs) {
                return new ClaimDecision(ClaimOutcome.IN_PROGRESS, existing, null);
            }
            return new ClaimDecision(ClaimOutcome.NEEDS_RECOVERY, existing, null);
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public OrderRecord commitOrder(String userId, String requestId, String claimToken,
                                   String sku, int qty, long nowMs, boolean crashAfterCommitBeforeIdem) {
        String idemKey = userId + "|" + requestId;
        txLock.lock();
        try {
            StockItem item = skus.get(sku);
            if (item == null) throw new BusinessException(ErrorCode.NOT_FOUND, "商品不存在: " + sku);
            // 业务唯一键兜底：避免重复成单
            String existingOrderNo = orderByUserRequest.get(idemKey);
            if (existingOrderNo != null) {
                return orders.get(existingOrderNo);
            }
            StockItem nextStock = item.reserve(qty);
            long n = ++seq;
            String orderNo = "ORD-" + n;
            String reservationNo = "RES-" + n;
            int totalCents = Math.multiplyExact(item.unitPriceCents(), qty);

            OrderRecord order = new OrderRecord(orderNo, userId, requestId, sku, qty, totalCents,
                    OrderStatus.WAIT_PAY, 1, nowMs);
            ReservationRecord reservation = new ReservationRecord(reservationNo, orderNo, userId, sku, qty,
                    ReservationStatus.RESERVED, 1);
            StockLedgerEntry ledger = new StockLedgerEntry("LDG-" + n, orderNo, reservationNo, sku,
                    "RESERVE", -qty, qty, 0);
            OutboxEvent event = new OutboxEvent("EVT-" + n, orderNo, "ORDER_CREATED", 1,
                    "orderNo=" + orderNo + ",userId=" + userId + ",sku=" + sku + ",qty=" + qty + ",cents=" + totalCents,
                    OutboxStatus.PENDING, null, 0, 0);
            AuditLogEntry audit = new AuditLogEntry("AUD-" + n, userId, "ORDER_CREATE", orderNo,
                    "sku=" + sku + ",qty=" + qty + ",cents=" + totalCents, nowMs);

            // 同事务提交全部事实
            skus.put(sku, nextStock);
            orders.put(orderNo, order);
            orderByUserRequest.put(idemKey, orderNo);
            reservationsByOrder.put(orderNo, reservation);
            ledgers.add(ledger);
            ledgerUnique.put(orderNo + "|RESERVE", ledger);
            outbox.add(event);
            audits.add(audit);
            appendWal("COMMIT_ORDER", orderNo, userId, requestId, sku, String.valueOf(qty),
                    String.valueOf(totalCents), String.valueOf(nowMs), String.valueOf(n));

            if (!crashAfterCommitBeforeIdem) {
                IdempotencyRecord prev = idempotency.get(idemKey);
                if (prev != null && claimToken.equals(prev.claimToken())) {
                    idempotency.put(idemKey, new IdempotencyRecord(
                            idemKey, userId, requestId, prev.fingerprint(), IdempotencyState.SUCCEEDED,
                            orderNo, claimToken, prev.leaseUntilMs()));
                    appendWal("MARK_IDEM_OK", idemKey, orderNo, claimToken);
                }
            }
            return order;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public String recoverIdempotency(String userId, String requestId, long nowMs) {
        String key = userId + "|" + requestId;
        txLock.lock();
        try {
            IdempotencyRecord record = idempotency.get(key);
            if (record == null) return "NO_RECORD";
            if (record.state() == IdempotencyState.SUCCEEDED) return "ALREADY_SUCCEEDED";
            String existingOrderNo = orderByUserRequest.get(key);
            if (existingOrderNo != null) {
                idempotency.put(key, new IdempotencyRecord(
                        key, userId, requestId, record.fingerprint(), IdempotencyState.SUCCEEDED,
                        existingOrderNo, record.claimToken(), record.leaseUntilMs()));
                appendWal("MARK_IDEM_OK", key, existingOrderNo, record.claimToken());
                return "BACKFILLED";
            }
            if (record.leaseUntilMs() <= nowMs) {
                idempotency.put(key, new IdempotencyRecord(
                        key, userId, requestId, record.fingerprint(), IdempotencyState.FAILED_RETRYABLE,
                        null, record.claimToken(), record.leaseUntilMs()));
                appendWal("MARK_IDEM_RETRYABLE", key);
                return "REEXECUTABLE";
            }
            return "STILL_CLAIMED";
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public OrderRecord getOrder(String userId, String orderNo) {
        txLock.lock();
        try {
            OrderRecord order = orders.get(orderNo);
            if (order == null) throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在: " + orderNo);
            if (!order.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "无权访问他人订单");
            return order;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public OrderRecord payOrder(String userId, String orderNo, long nowMs) {
        txLock.lock();
        try {
            OrderRecord order = orders.get(orderNo);
            if (order == null) throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在: " + orderNo);
            if (!order.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "无权支付他人订单");
            if (order.status() != OrderStatus.WAIT_PAY) {
                throw new BusinessException(ErrorCode.STATE_CONFLICT, "当前状态不可支付: " + order.status());
            }
            ReservationRecord res = reservationsByOrder.get(orderNo);
            if (res == null || res.status() != ReservationStatus.RESERVED || !res.userId().equals(userId)) {
                throw new BusinessException(ErrorCode.STATE_CONFLICT, "预扣归属状态异常");
            }
            StockItem nextStock = skus.get(order.sku()).confirm(order.quantity());
            int nextVersion = order.version() + 1;
            OrderRecord paid = new OrderRecord(order.orderNo(), order.userId(), order.requestId(), order.sku(),
                    order.quantity(), order.totalAmountCents(), OrderStatus.PAID, nextVersion, order.createdAtMs());
            ReservationRecord confirmed = new ReservationRecord(res.reservationNo(), res.orderNo(), res.userId(),
                    res.sku(), res.quantity(), ReservationStatus.CONFIRMED, nextVersion);
            long n = ++seq;
            StockLedgerEntry ledger = new StockLedgerEntry("LDG-" + n, orderNo, res.reservationNo(), order.sku(),
                    "CONFIRM", 0, -order.quantity(), order.quantity());
            OutboxEvent event = new OutboxEvent("EVT-" + n, orderNo, "ORDER_PAID", nextVersion,
                    "orderNo=" + orderNo + ",cents=" + order.totalAmountCents(), OutboxStatus.PENDING, null, 0, 0);
            AuditLogEntry audit = new AuditLogEntry("AUD-" + n, userId, "ORDER_PAY", orderNo,
                    "cents=" + order.totalAmountCents(), nowMs);

            skus.put(order.sku(), nextStock);
            orders.put(orderNo, paid);
            reservationsByOrder.put(orderNo, confirmed);
            ledgers.add(ledger);
            ledgerUnique.put(orderNo + "|CONFIRM", ledger);
            outbox.add(event);
            audits.add(audit);
            appendWal("PAY_ORDER", orderNo, userId, String.valueOf(nowMs), String.valueOf(n));
            return paid;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public OrderRecord cancelOrder(String userId, String orderNo, long nowMs) {
        txLock.lock();
        try {
            OrderRecord order = orders.get(orderNo);
            if (order == null) throw new BusinessException(ErrorCode.NOT_FOUND, "订单不存在: " + orderNo);
            if (!order.userId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "无权取消他人订单");
            if (order.status() != OrderStatus.WAIT_PAY) {
                throw new BusinessException(ErrorCode.STATE_CONFLICT, "当前状态不可取消: " + order.status());
            }
            ReservationRecord res = reservationsByOrder.get(orderNo);
            if (res == null || res.status() != ReservationStatus.RESERVED || !res.userId().equals(userId)) {
                throw new BusinessException(ErrorCode.STATE_CONFLICT, "预扣归属状态异常");
            }
            StockItem nextStock = skus.get(order.sku()).release(order.quantity());
            int nextVersion = order.version() + 1;
            OrderRecord cancelled = new OrderRecord(order.orderNo(), order.userId(), order.requestId(), order.sku(),
                    order.quantity(), order.totalAmountCents(), OrderStatus.CANCELLED, nextVersion, order.createdAtMs());
            ReservationRecord released = new ReservationRecord(res.reservationNo(), res.orderNo(), res.userId(),
                    res.sku(), res.quantity(), ReservationStatus.RELEASED, nextVersion);
            long n = ++seq;
            StockLedgerEntry ledger = new StockLedgerEntry("LDG-" + n, orderNo, res.reservationNo(), order.sku(),
                    "RELEASE", order.quantity(), -order.quantity(), 0);
            OutboxEvent event = new OutboxEvent("EVT-" + n, orderNo, "ORDER_CANCELLED", nextVersion,
                    "orderNo=" + orderNo + ",qty=" + order.quantity(), OutboxStatus.PENDING, null, 0, 0);
            AuditLogEntry audit = new AuditLogEntry("AUD-" + n, userId, "ORDER_CANCEL", orderNo,
                    "qty=" + order.quantity(), nowMs);

            skus.put(order.sku(), nextStock);
            orders.put(orderNo, cancelled);
            reservationsByOrder.put(orderNo, released);
            ledgers.add(ledger);
            ledgerUnique.put(orderNo + "|RELEASE", ledger);
            outbox.add(event);
            audits.add(audit);
            appendWal("CANCEL_ORDER", orderNo, userId, String.valueOf(nowMs), String.valueOf(n));
            return cancelled;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public List<OutboxEvent> claimOutbox(String owner, long nowMs, long leaseMs, int batchSize) {
        txLock.lock();
        try {
            List<OutboxEvent> claimed = new ArrayList<>();
            for (int i = 0; i < outbox.size() && claimed.size() < batchSize; i++) {
                OutboxEvent e = outbox.get(i);
                boolean claimable = e.status() == OutboxStatus.PENDING
                        || (e.status() == OutboxStatus.CLAIMED && e.leaseUntilMs() < nowMs);
                if (!claimable) continue;
                OutboxEvent updated = new OutboxEvent(e.eventId(), e.orderNo(), e.eventType(),
                        e.aggregateVersion(), e.payload(), OutboxStatus.CLAIMED, owner, nowMs + leaseMs, e.retryCount());
                outbox.set(i, updated);
                claimed.add(updated);
                appendWal("CLAIM_OUTBOX", e.eventId(), owner, String.valueOf(nowMs + leaseMs));
            }
            return claimed;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public boolean confirmOutbox(String eventId, String owner) {
        txLock.lock();
        try {
            for (int i = 0; i < outbox.size(); i++) {
                OutboxEvent e = outbox.get(i);
                if (!e.eventId().equals(eventId)) continue;
                if (e.status() != OutboxStatus.CLAIMED || !owner.equals(e.owner())) return false;
                outbox.set(i, new OutboxEvent(e.eventId(), e.orderNo(), e.eventType(),
                        e.aggregateVersion(), e.payload(), OutboxStatus.PUBLISHED, owner, e.leaseUntilMs(), e.retryCount()));
                appendWal("CONFIRM_OUTBOX", eventId, owner);
                return true;
            }
            return false;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public boolean failOutbox(String eventId, String owner, int maxRetries) {
        txLock.lock();
        try {
            for (int i = 0; i < outbox.size(); i++) {
                OutboxEvent e = outbox.get(i);
                if (!e.eventId().equals(eventId)) continue;
                if (e.status() != OutboxStatus.CLAIMED || !owner.equals(e.owner())) return false;
                int nextRetries = e.retryCount() + 1;
                OutboxStatus nextStatus = nextRetries > maxRetries ? OutboxStatus.FAILED : OutboxStatus.PENDING;
                outbox.set(i, new OutboxEvent(e.eventId(), e.orderNo(), e.eventType(),
                        e.aggregateVersion(), e.payload(), nextStatus, null, 0, nextRetries));
                appendWal("FAIL_OUTBOX", eventId, owner, String.valueOf(nextStatus), String.valueOf(nextRetries));
                return true;
            }
            return false;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public boolean consumeEventIdempotently(String eventId, String orderNo, String eventType) {
        txLock.lock();
        try {
            if (consumedEvents.containsKey(eventId)) return false;
            consumedEvents.put(eventId, orderNo + ":" + eventType);
            appendWal("CONSUME_EVT", eventId, orderNo, eventType);
            return true;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public List<String> reconcile() {
        txLock.lock();
        try {
            List<String> diffs = new ArrayList<>();
            Map<String, Integer> expectedLocked = new HashMap<>();
            Map<String, Integer> expectedSold = new HashMap<>();
            for (OrderRecord order : orders.values()) {
                ReservationRecord res = reservationsByOrder.get(order.orderNo());
                if (res == null) {
                    diffs.add("MISSING_RESERVATION:" + order.orderNo());
                    continue;
                }
                if (order.status() == OrderStatus.WAIT_PAY && res.status() != ReservationStatus.RESERVED) {
                    diffs.add("RES_MISMATCH_WAIT_PAY:" + order.orderNo());
                } else if (order.status() == OrderStatus.PAID && res.status() != ReservationStatus.CONFIRMED) {
                    diffs.add("RES_MISMATCH_PAID:" + order.orderNo());
                } else if (order.status() == OrderStatus.CANCELLED && res.status() != ReservationStatus.RELEASED) {
                    diffs.add("RES_MISMATCH_CANCELLED:" + order.orderNo());
                }
                if (res.status() == ReservationStatus.RESERVED) expectedLocked.merge(order.sku(), order.quantity(), Integer::sum);
                if (res.status() == ReservationStatus.CONFIRMED) expectedSold.merge(order.sku(), order.quantity(), Integer::sum);
                if (!ledgerUnique.containsKey(order.orderNo() + "|RESERVE")) diffs.add("MISSING_RESERVE_LEDGER:" + order.orderNo());
            }
            for (StockItem item : skus.values()) {
                int expL = expectedLocked.getOrDefault(item.sku(), 0);
                int expS = expectedSold.getOrDefault(item.sku(), 0);
                if (item.locked() != expL) diffs.add("LOCKED_DIFF:" + item.sku() + ":" + item.locked() + "!=" + expL);
                if (item.sold() != expS) diffs.add("SOLD_DIFF:" + item.sku() + ":" + item.sold() + "!=" + expS);
                if (item.available() + item.locked() + item.sold() != item.total()) {
                    diffs.add("TOTAL_DIFF:" + item.sku());
                }
            }
            for (OutboxEvent event : outbox) {
                if (event.status() == OutboxStatus.PUBLISHED && !consumedEvents.containsKey(event.eventId())) {
                    diffs.add("PUBLISHED_NOT_CONSUMED:" + event.eventId());
                }
            }
            return diffs;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public List<AuditLogEntry> auditLogs() {
        txLock.lock();
        try { return List.copyOf(audits); } finally { txLock.unlock(); }
    }

    @Override
    public Map<String, String> consumedEvents() {
        txLock.lock();
        try { return Map.copyOf(consumedEvents); } finally { txLock.unlock(); }
    }

    private void appendWal(String op, String... fields) {
        if (walFile == null) return;
        StringBuilder line = new StringBuilder(op);
        for (String field : fields) {
            line.append('|').append(Base64.getEncoder().encodeToString((field == null ? "" : field).getBytes(StandardCharsets.UTF_8)));
        }
        line.append('\n');
        try {
            Path parent = walFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(walFile, line.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("WAL 写入失败", e);
        }
    }

    private void replayFromDisk() {
        try {
            for (String raw : Files.readAllLines(walFile, StandardCharsets.UTF_8)) {
                if (raw.isBlank()) continue;
                String[] parts = raw.split("\\|");
                String op = parts[0];
                switch (op) {
                    case "SEED_SKU" -> {
                        String sku = dec(parts[1]);
                        if (!skus.containsKey(sku)) {
                            int price = Integer.parseInt(dec(parts[2]));
                            int total = Integer.parseInt(dec(parts[3]));
                            skus.put(sku, new StockItem(sku, price, total, total, 0, 0));
                        }
                    }
                    case "CLAIM_IDEM" -> {
                        String key = dec(parts[1]);
                        idempotency.put(key, new IdempotencyRecord(key, dec(parts[2]), dec(parts[3]), dec(parts[4]),
                                IdempotencyState.CLAIMED, null, dec(parts[5]), Long.parseLong(dec(parts[6]))));
                    }
                    case "COMMIT_ORDER" -> {
                        String orderNo = dec(parts[1]), userId = dec(parts[2]), reqId = dec(parts[3]), sku = dec(parts[4]);
                        int qty = Integer.parseInt(dec(parts[5])), cents = Integer.parseInt(dec(parts[6]));
                        long nowMs = Long.parseLong(dec(parts[7])), n = Long.parseLong(dec(parts[8]));
                        seq = Math.max(seq, n);
                        skus.put(sku, skus.get(sku).reserve(qty));
                        orders.put(orderNo, new OrderRecord(orderNo, userId, reqId, sku, qty, cents, OrderStatus.WAIT_PAY, 1, nowMs));
                        orderByUserRequest.put(userId + "|" + reqId, orderNo);
                        String resNo = "RES-" + n;
                        reservationsByOrder.put(orderNo, new ReservationRecord(resNo, orderNo, userId, sku, qty, ReservationStatus.RESERVED, 1));
                        StockLedgerEntry l = new StockLedgerEntry("LDG-" + n, orderNo, resNo, sku, "RESERVE", -qty, qty, 0);
                        ledgers.add(l);
                        ledgerUnique.put(orderNo + "|RESERVE", l);
                        outbox.add(new OutboxEvent("EVT-" + n, orderNo, "ORDER_CREATED", 1,
                                "orderNo=" + orderNo + ",userId=" + userId + ",sku=" + sku + ",qty=" + qty + ",cents=" + cents,
                                OutboxStatus.PENDING, null, 0, 0));
                        audits.add(new AuditLogEntry("AUD-" + n, userId, "ORDER_CREATE", orderNo,
                                "sku=" + sku + ",qty=" + qty + ",cents=" + cents, nowMs));
                    }
                    case "MARK_IDEM_OK" -> {
                        String key = dec(parts[1]), orderNo = dec(parts[2]), token = dec(parts[3]);
                        IdempotencyRecord prev = idempotency.get(key);
                        if (prev != null) {
                            idempotency.put(key, new IdempotencyRecord(key, prev.userId(), prev.requestId(), prev.fingerprint(),
                                    IdempotencyState.SUCCEEDED, orderNo, token, prev.leaseUntilMs()));
                        }
                    }
                    case "MARK_IDEM_RETRYABLE" -> {
                        String key = dec(parts[1]);
                        IdempotencyRecord prev = idempotency.get(key);
                        if (prev != null) {
                            idempotency.put(key, new IdempotencyRecord(key, prev.userId(), prev.requestId(), prev.fingerprint(),
                                    IdempotencyState.FAILED_RETRYABLE, null, prev.claimToken(), prev.leaseUntilMs()));
                        }
                    }
                    case "PAY_ORDER" -> {
                        String orderNo = dec(parts[1]), userId = dec(parts[2]);
                        long nowMs = Long.parseLong(dec(parts[3])), n = Long.parseLong(dec(parts[4]));
                        seq = Math.max(seq, n);
                        OrderRecord o = orders.get(orderNo);
                        ReservationRecord r = reservationsByOrder.get(orderNo);
                        skus.put(o.sku(), skus.get(o.sku()).confirm(o.quantity()));
                        int ver = o.version() + 1;
                        orders.put(orderNo, new OrderRecord(o.orderNo(), o.userId(), o.requestId(), o.sku(), o.quantity(),
                                o.totalAmountCents(), OrderStatus.PAID, ver, o.createdAtMs()));
                        reservationsByOrder.put(orderNo, new ReservationRecord(r.reservationNo(), r.orderNo(), r.userId(),
                                r.sku(), r.quantity(), ReservationStatus.CONFIRMED, ver));
                        StockLedgerEntry l = new StockLedgerEntry("LDG-" + n, orderNo, r.reservationNo(), o.sku(),
                                "CONFIRM", 0, -o.quantity(), o.quantity());
                        ledgers.add(l);
                        ledgerUnique.put(orderNo + "|CONFIRM", l);
                        outbox.add(new OutboxEvent("EVT-" + n, orderNo, "ORDER_PAID", ver,
                                "orderNo=" + orderNo + ",cents=" + o.totalAmountCents(), OutboxStatus.PENDING, null, 0, 0));
                        audits.add(new AuditLogEntry("AUD-" + n, userId, "ORDER_PAY", orderNo, "cents=" + o.totalAmountCents(), nowMs));
                    }
                    case "CANCEL_ORDER" -> {
                        String orderNo = dec(parts[1]), userId = dec(parts[2]);
                        long nowMs = Long.parseLong(dec(parts[3])), n = Long.parseLong(dec(parts[4]));
                        seq = Math.max(seq, n);
                        OrderRecord o = orders.get(orderNo);
                        ReservationRecord r = reservationsByOrder.get(orderNo);
                        skus.put(o.sku(), skus.get(o.sku()).release(o.quantity()));
                        int ver = o.version() + 1;
                        orders.put(orderNo, new OrderRecord(o.orderNo(), o.userId(), o.requestId(), o.sku(), o.quantity(),
                                o.totalAmountCents(), OrderStatus.CANCELLED, ver, o.createdAtMs()));
                        reservationsByOrder.put(orderNo, new ReservationRecord(r.reservationNo(), r.orderNo(), r.userId(),
                                r.sku(), r.quantity(), ReservationStatus.RELEASED, ver));
                        StockLedgerEntry l = new StockLedgerEntry("LDG-" + n, orderNo, r.reservationNo(), o.sku(),
                                "RELEASE", o.quantity(), -o.quantity(), 0);
                        ledgers.add(l);
                        ledgerUnique.put(orderNo + "|RELEASE", l);
                        outbox.add(new OutboxEvent("EVT-" + n, orderNo, "ORDER_CANCELLED", ver,
                                "orderNo=" + orderNo + ",qty=" + o.quantity(), OutboxStatus.PENDING, null, 0, 0));
                        audits.add(new AuditLogEntry("AUD-" + n, userId, "ORDER_CANCEL", orderNo, "qty=" + o.quantity(), nowMs));
                    }
                    case "CLAIM_OUTBOX" -> {
                        String evtId = dec(parts[1]), owner = dec(parts[2]);
                        long until = Long.parseLong(dec(parts[3]));
                        for (int i = 0; i < outbox.size(); i++) {
                            OutboxEvent e = outbox.get(i);
                            if (e.eventId().equals(evtId)) {
                                outbox.set(i, new OutboxEvent(e.eventId(), e.orderNo(), e.eventType(), e.aggregateVersion(),
                                        e.payload(), OutboxStatus.CLAIMED, owner, until, e.retryCount()));
                            }
                        }
                    }
                    case "CONFIRM_OUTBOX" -> {
                        String evtId = dec(parts[1]), owner = dec(parts[2]);
                        for (int i = 0; i < outbox.size(); i++) {
                            OutboxEvent e = outbox.get(i);
                            if (e.eventId().equals(evtId)) {
                                outbox.set(i, new OutboxEvent(e.eventId(), e.orderNo(), e.eventType(), e.aggregateVersion(),
                                        e.payload(), OutboxStatus.PUBLISHED, owner, e.leaseUntilMs(), e.retryCount()));
                            }
                        }
                    }
                    case "FAIL_OUTBOX" -> {
                        String evtId = dec(parts[1]);
                        OutboxStatus nextStatus = OutboxStatus.valueOf(dec(parts[3]));
                        int retries = Integer.parseInt(dec(parts[4]));
                        for (int i = 0; i < outbox.size(); i++) {
                            OutboxEvent e = outbox.get(i);
                            if (e.eventId().equals(evtId)) {
                                outbox.set(i, new OutboxEvent(e.eventId(), e.orderNo(), e.eventType(), e.aggregateVersion(),
                                        e.payload(), nextStatus, null, 0, retries));
                            }
                        }
                    }
                    case "CONSUME_EVT" -> consumedEvents.put(dec(parts[1]), dec(parts[2]) + ":" + dec(parts[3]));
                    default -> throw new IllegalStateException("未知 WAL 操作: " + op);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("WAL 重放失败", e);
        }
    }

    private static String dec(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path tempDir = Files.createTempDirectory("wal-order-store-");
        try {
            Path wal = tempDir.resolve("orders.wal");
            WalOrderStore store = new WalOrderStore(wal);
            store.seedSku("sku-java", 5000, 10);

            // 1) 模拟提交订单成功但写回幂等状态前进程崩溃，重启重放 + 恢复核查
            String fp = fingerprint("u1", "sku-java", 2);
            ClaimDecision claim = store.claimIdempotency("u1", "req-crash", fp, "tok-1", 0, 5000);
            check(claim.outcome() == ClaimOutcome.ACQUIRED, "首次应抢到执行权");
            OrderRecord created = store.commitOrder("u1", "req-crash", "tok-1", "sku-java", 2, 100, true);
            check(created.totalAmountCents() == 10000, "金额应由服务端计算");

            // 重启：新实例从同一 WAL 文件恢复状态
            WalOrderStore restarted = new WalOrderStore(wal);
            ClaimDecision expired = restarted.claimIdempotency("u1", "req-crash", fp, "tok-2", 6000, 5000);
            check(expired.outcome() == ClaimOutcome.NEEDS_RECOVERY, "租约过期应走恢复核查");
            check("BACKFILLED".equals(restarted.recoverIdempotency("u1", "req-crash", 6000)), "应反查订单回填幂等记录");
            ClaimDecision replayed = restarted.claimIdempotency("u1", "req-crash", fp, "tok-3", 6100, 5000);
            check(replayed.outcome() == ClaimOutcome.REPLAY && replayed.existingOrder().orderNo().equals(created.orderNo()),
                    "回填后应准确回放原订单");

            // 2) 重启后支付与取消竞争：只有一个赢家
            OrderRecord paid = restarted.payOrder("u1", created.orderNo(), 6200);
            check(paid.status() == OrderStatus.PAID, "支付应成功");
            boolean cancelRejected = false;
            try {
                restarted.cancelOrder("u1", created.orderNo(), 6300);
            } catch (BusinessException e) {
                cancelRejected = e.code == ErrorCode.STATE_CONFLICT;
            }
            check(cancelRejected, "已支付不可再取消");
            check(restarted.getSku("sku-java").sold() == 2 && restarted.getSku("sku-java").available() == 8, "重启后库存守恒");
            check(restarted.reconcile().isEmpty(), "对账应无差异: " + restarted.reconcile());
            check(restarted.auditLogs().size() == 2, "应记录 2 条强审计");

            System.out.println("PASS order.infrastructure.WalOrderStore: atomic tx, WAL crash recovery, backfill, conflict, reconcile");
        } finally {
            Files.walk(tempDir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
