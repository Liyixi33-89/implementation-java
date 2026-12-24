package reservation;

/**
 * 项目二本地预扣恢复切片的模型与异常（零第三方依赖，对应
 * 02-architecture/local-reservation-recovery.md 的双日志契约）。
 */
public final class ReservationModels {
    private ReservationModels() {}

    /** 请求日志中协调者追加的状态类型。 */
    public enum RequestKind { INIT, DISPATCHED, RESERVED, SOLD_OUT }

    /** 回执日志中模拟库存适配器给出的决定。 */
    public enum Decision { RESERVED, SOLD_OUT }

    /** reserve() 的对外结果分类。 */
    public enum Status { RESERVED, SOLD_OUT, UNKNOWN, CONFLICT, FROZEN, STALE_EPOCH, INVALID }

    public record Outcome(Status status, String userId, String requestId, String sku, int quantity,
                          boolean replayed, int availableAfter) {}

    public record RequestRecord(long seq, RequestKind kind, String userId, String requestId,
                                String sku, int quantity) {}

    public record ReceiptRecord(long seq, String userId, String requestId, String sku,
                                int quantity, long epoch, Decision decision) {}

    /** 模拟中断注入点：在对应记录持久化后立即中断，不执行后续动作。 */
    public enum FaultPoint { NONE, AFTER_INIT, AFTER_DISPATCHED, AFTER_RECEIPT }

    public static final class SimulatedCrashException extends RuntimeException {
        public SimulatedCrashException(String message) { super(message); }
    }

    /** 双日志缺失/截断/校验和不符/跨日志不一致时拒绝启动。 */
    public static final class LogIntegrityException extends RuntimeException {
        public LogIntegrityException(String message) { super(message); }
        public LogIntegrityException(String message, Throwable cause) { super(message, cause); }
    }

    public static String keyOf(String userId, String requestId) {
        return userId + "\u0000" + requestId;
    }

    /** 预扣号由结构化的 (userId, requestId) 稳定标识。 */
    public static String reservationNo(String userId, String requestId) {
        return "rsv:" + userId + ":" + requestId;
    }

    public static void main(String[] args) {
        if (!keyOf("u1", "r1").equals("u1\u0000r1")) throw new AssertionError("keyOf 应包含分隔符");
        if (keyOf("u1", "r1").equals(keyOf("u12", "r1"))) throw new AssertionError("不同用户请求键不得碰撞");
        if (!reservationNo("u1", "r1").equals("rsv:u1:r1")) throw new AssertionError("预扣号应由 (userId, requestId) 稳定生成");
        System.out.println("PASS reservation.ReservationModels: key uniqueness, reservationNo");
    }
}
