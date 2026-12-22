import java.util.HashMap;
import java.util.Map;

public final class IdempotencyDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Request(String requestId, String sku, int quantity) {}

    record Order(String orderNo, String sku, int quantity) {}

    enum State { CLAIMED, SUCCEEDED, FAILED_RETRYABLE }

    static final class IdempotencyRecord {
        final String requestId;
        final String fingerprint;
        State state = State.CLAIMED;
        Order result;
        String claimToken;
        long leaseUntil;

        IdempotencyRecord(String requestId, String fingerprint, String token, long leaseUntil) {
            this.requestId = requestId;
            this.fingerprint = fingerprint;
            this.claimToken = token;
            this.leaseUntil = leaseUntil;
        }
    }

    /** 模拟 idempotency_record 表（唯一键 (user, requestId)）+ 业务订单表（唯一键 requestId）。 */
    static final class IdempotencyService {
        final Map<String, IdempotencyRecord> records = new HashMap<>();
        final Map<String, Order> ordersByRequest = new HashMap<>();
        int executions;

        String claim(String requestId, String fingerprint, String token, long now, long ttl) {
            IdempotencyRecord existing = records.get(requestId);
            if (existing == null) {
                records.put(requestId, new IdempotencyRecord(requestId, fingerprint, token, now + ttl));
                return "ACQUIRED";
            }
            if (!existing.fingerprint.equals(fingerprint)) return "CONFLICT";
            if (existing.state == State.SUCCEEDED) return "REPLAY";
            if (existing.state == State.CLAIMED && existing.leaseUntil > now) return "IN_PROGRESS";
            // 租约过期：不能直接重入，需恢复核查
            return "NEEDS_RECOVERY";
        }

        /** 执行业务：仅在调用方拿到 ACQUIRED 时调用；返回结果并回写记录。 */
        Order execute(Request request, String token, long now) {
            executions++;
            // 业务唯一键兜底：即使重复执行也只产生一个订单
            Order existing = ordersByRequest.get(request.requestId());
            if (existing != null) return existing;
            Order order = new Order("O" + (ordersByRequest.size() + 1), request.sku(), request.quantity());
            ordersByRequest.put(request.requestId(), order);
            IdempotencyRecord record = records.get(request.requestId());
            record.state = State.SUCCEEDED;
            record.result = order;
            record.claimToken = token;
            return order;
        }

        /** 恢复：租约过期后先反查业务是否已成功；成功则回填，否则允许重执行。 */
        String recover(String requestId, long now) {
            IdempotencyRecord record = records.get(requestId);
            if (record == null) return "NO_RECORD";
            if (record.state == State.SUCCEEDED) return "ALREADY_SUCCEEDED";
            Order order = ordersByRequest.get(requestId);
            if (order != null) {
                record.state = State.SUCCEEDED;
                record.result = order;
                return "BACKFILLED";
            }
            if (record.leaseUntil <= now) {
                record.state = State.FAILED_RETRYABLE;
                return "REEXECUTABLE";
            }
            return "STILL_CLAIMED";
        }
    }

    public static void main(String[] args) {
        IdempotencyService service = new IdempotencyService();

        // 1) 首次请求：claim 成功，执行业务，记录 SUCCEEDED
        Request first = new Request("r1", "book", 2);
        String fp = first.sku() + ":" + first.quantity();
        check(service.claim("r1", fp, "token-1", 0, 60).equals("ACQUIRED"), "首次应抢到执行权");
        Order order = service.execute(first, "token-1", 0);
        check(order.orderNo().equals("O1"), "订单号错误");
        check(service.executions == 1, "应执行一次");

        // 2) 重复请求：SUCCEEDED → REPLAY 原结果，不重复执行
        check(service.claim("r1", fp, "token-2", 10, 60).equals("REPLAY"), "已完成应回放");
        check(service.executions == 1, "重复请求不应重新执行");

        // 3) 同键不同参数：CONFLICT，不能复用响应
        check(service.claim("r1", "book:3", "token-3", 10, 60).equals("CONFLICT"), "指纹不同应冲突");

        // 4) 并发进行中：第二个请求看到 CLAIMED 且未过期 → IN_PROGRESS
        check(service.claim("r2", "pen:1", "token-4", 0, 60).equals("ACQUIRED"), "r2 抢到执行权");
        check(service.claim("r2", "pen:1", "token-5", 5, 60).equals("IN_PROGRESS"), "处理中应返回进行中");

        // 5) 租约过期：触发恢复核查，而不是直接重入
        check(service.claim("r2", "pen:1", "token-5", 100, 60).equals("NEEDS_RECOVERY"),
                "租约过期应走恢复核查");

        // 6) 恢复核查：业务没成功 → 允许重新执行
        check(service.recover("r2", 100).equals("REEXECUTABLE"), "业务未成功应可重执行");
        service.execute(new Request("r2", "pen", 1), "token-6", 100);
        check(service.executions == 2, "恢复后执行应增加执行次数");

        // 7) 业务已成功但记录状态没回写（模拟业务提交后宕机）：恢复核查应回填原结果
        IdempotencyService crash = new IdempotencyService();
        crash.claim("r3", "book:1", "token-x", 0, 60);
        crash.ordersByRequest.put("r3", new Order("O9", "book", 1)); // 业务已成功，记录仍是 CLAIMED
        check(crash.recover("r3", 100).equals("BACKFILLED"), "应通过业务反查回填");
        check(crash.records.get("r3").result.orderNo().equals("O9"), "应回填原结果");

        // 8) 业务唯一键兜底：重复执行同一 requestId 只产生一个订单
        int before = crash.ordersByRequest.size();
        crash.execute(new Request("r3", "book", 1), "token-y", 100);
        check(crash.ordersByRequest.size() == before, "业务唯一键应防止重复订单");

        System.out.println("PASS IdempotencyDemo: claim/fingerprint/replay, in-progress, lease recovery, backfill, unique-key fallback");
    }
}