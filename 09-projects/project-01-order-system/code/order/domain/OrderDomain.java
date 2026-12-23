package order.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 订单域核心模型、错误码与仓储边界端口（纯领域层，不依赖 HTTP 或持久化实现）。
 */
public final class OrderDomain {
    public enum ErrorCode {
        UNAUTHORIZED(401),
        FORBIDDEN(403),
        VALIDATION_ERROR(400),
        NOT_FOUND(404),
        INSUFFICIENT_STOCK(422),
        IDEMPOTENCY_CONFLICT(409),
        IN_PROGRESS(409),
        NEEDS_RECOVERY(409),
        STATE_CONFLICT(409);

        public final int httpStatus;

        ErrorCode(int httpStatus) {
            this.httpStatus = httpStatus;
        }
    }

    public record FieldError(String field, String code, String message) {}

    public static final class BusinessException extends RuntimeException {
        public final ErrorCode code;
        public final List<FieldError> errors;

        public BusinessException(ErrorCode code, String message) {
            this(code, message, List.of());
        }

        public BusinessException(ErrorCode code, String message, List<FieldError> errors) {
            super(message);
            this.code = code;
            this.errors = List.copyOf(errors);
        }
    }

    public enum OrderStatus { WAIT_PAY, PAID, CANCELLED }

    public enum ReservationStatus { RESERVED, CONFIRMED, RELEASED }

    public enum IdempotencyState { CLAIMED, SUCCEEDED, FAILED_RETRYABLE }

    public enum OutboxStatus { PENDING, CLAIMED, PUBLISHED, FAILED }

    public enum ClaimOutcome { ACQUIRED, REPLAY, CONFLICT, IN_PROGRESS, NEEDS_RECOVERY }

    public record StockItem(String sku, int unitPriceCents, int total, int available, int locked, int sold) {
        public StockItem {
            if (sku == null || sku.isBlank()) throw new IllegalArgumentException("sku 不能为空");
            if (unitPriceCents <= 0) throw new IllegalArgumentException("单价必须为正");
            if (available < 0 || locked < 0 || sold < 0 || available + locked + sold != total) {
                throw new IllegalArgumentException("库存守恒破坏: " + sku);
            }
        }

        public StockItem reserve(int qty) {
            if (qty <= 0) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "数量必须为正");
            if (available < qty) throw new BusinessException(ErrorCode.INSUFFICIENT_STOCK, "库存不足: " + sku);
            return new StockItem(sku, unitPriceCents, total, available - qty, locked + qty, sold);
        }

        public StockItem confirm(int qty) {
            if (qty <= 0 || locked < qty) throw new IllegalStateException("locked 库存异常: " + sku);
            return new StockItem(sku, unitPriceCents, total, available, locked - qty, sold + qty);
        }

        public StockItem release(int qty) {
            if (qty <= 0 || locked < qty) throw new IllegalStateException("locked 库存异常: " + sku);
            return new StockItem(sku, unitPriceCents, total, available + qty, locked - qty, sold);
        }
    }

    public record OrderRecord(
            String orderNo,
            String userId,
            String requestId,
            String sku,
            int quantity,
            int totalAmountCents,
            OrderStatus status,
            int version,
            long createdAtMs) {}

    public record ReservationRecord(
            String reservationNo,
            String orderNo,
            String userId,
            String sku,
            int quantity,
            ReservationStatus status,
            int version) {}

    public record StockLedgerEntry(
            String ledgerId,
            String orderNo,
            String reservationNo,
            String sku,
            String action,
            int deltaAvailable,
            int deltaLocked,
            int deltaSold) {}

    public record IdempotencyRecord(
            String idempotencyKey,
            String userId,
            String requestId,
            String fingerprint,
            IdempotencyState state,
            String orderNo,
            String claimToken,
            long leaseUntilMs) {}

    public record OutboxEvent(
            String eventId,
            String orderNo,
            String eventType,
            int aggregateVersion,
            String payload,
            OutboxStatus status,
            String owner,
            long leaseUntilMs,
            int retryCount) {}

    public record AuditLogEntry(String auditId, String userId, String action, String targetId, String detail, long atMs) {}

    public record ClaimDecision(ClaimOutcome outcome, IdempotencyRecord existing, OrderRecord existingOrder) {}

    public record PlaceOrderResult(OrderRecord order, boolean replayed) {}

    public interface OrderStorePort {
        void seedSku(String sku, int unitPriceCents, int totalStock);
        StockItem getSku(String sku);
        ClaimDecision claimIdempotency(String userId, String requestId, String fingerprint, String claimToken, long nowMs, long leaseMs);
        OrderRecord commitOrder(String userId, String requestId, String claimToken, String sku, int qty, long nowMs, boolean crashAfterCommitBeforeIdem);
        String recoverIdempotency(String userId, String requestId, long nowMs);
        OrderRecord getOrder(String userId, String orderNo);
        OrderRecord payOrder(String userId, String orderNo, long nowMs);
        OrderRecord cancelOrder(String userId, String orderNo, long nowMs);
        List<OutboxEvent> claimOutbox(String owner, long nowMs, long leaseMs, int batchSize);
        boolean confirmOutbox(String eventId, String owner);
        boolean failOutbox(String eventId, String owner, int maxRetries);
        boolean consumeEventIdempotently(String eventId, String orderNo, String eventType);
        List<String> reconcile();
        List<AuditLogEntry> auditLogs();
        Map<String, String> consumedEvents();
    }

    public static String fingerprint(String userId, String sku, int quantity) {
        String raw = userId + "|" + sku + "|" + quantity;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        StockItem item = new StockItem("sku-book", 3500, 10, 10, 0, 0);
        StockItem reserved = item.reserve(3);
        check(reserved.available() == 7 && reserved.locked() == 3 && reserved.sold() == 0, "预扣守恒错误");
        StockItem confirmed = reserved.confirm(2);
        check(confirmed.available() == 7 && confirmed.locked() == 1 && confirmed.sold() == 2, "确认守恒错误");
        StockItem released = confirmed.release(1);
        check(released.available() == 8 && released.locked() == 0 && released.sold() == 2, "释放守恒错误");

        boolean rejected = false;
        try {
            item.reserve(11);
        } catch (BusinessException e) {
            rejected = e.code == ErrorCode.INSUFFICIENT_STOCK;
        }
        check(rejected, "超库存应抛 INSUFFICIENT_STOCK");

        String fp1 = fingerprint("u1", "sku-book", 2);
        String fp2 = fingerprint("u1", "sku-book", 3);
        check(fp1.length() == 64 && !fp1.equals(fp2), "指纹应稳定且区分参数");

        System.out.println("PASS order.domain.OrderDomain: stock conservation, error codes, fingerprint");
    }
}
