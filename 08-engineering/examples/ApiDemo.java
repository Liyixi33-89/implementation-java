import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class ApiDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record CreateOrderRequest(String requestId, String sku, int quantity, BigDecimal clientAmount) {}

    record ApiResponse(int status, String code, String data) {}

    record StoredOrder(String orderNo, String sku, int quantity, BigDecimal amount) {}

    static final class OrderApi {
        final Map<String, BigDecimal> prices = Map.of(
                "book", new BigDecimal("39.90"),
                "pen", new BigDecimal("3.50"));
        final Map<String, ApiResponse> requests = new ConcurrentHashMap<>();
        final Map<String, StoredOrder> orders = new ConcurrentHashMap<>();
        final AtomicInteger sequence = new AtomicInteger();

        ApiResponse create(CreateOrderRequest request) {
            if (request == null) return new ApiResponse(400, "INVALID_ARGUMENT", null);
            if (request.requestId() == null || request.requestId().isBlank() || request.requestId().length() > 64) {
                return new ApiResponse(400, "INVALID_REQUEST_ID", null);
            }
            if (request.sku() == null || request.sku().isBlank()) {
                return new ApiResponse(400, "INVALID_SKU", null);
            }
            if (request.quantity() < 1 || request.quantity() > 5) {
                return new ApiResponse(400, "INVALID_QUANTITY", null);
            }
            // 请求指纹：同一 requestId 不同参数必须冲突，不能复用响应
            String fingerprint = request.sku() + ":" + request.quantity();
            ApiResponse previous = requests.get(request.requestId());
            if (previous != null) {
                if (!previous.data().endsWith("|" + fingerprint)) {
                    return new ApiResponse(409, "REQUEST_CONFLICT", null);
                }
                return previous;
            }
            BigDecimal price = prices.get(request.sku());
            if (price == null) return new ApiResponse(404, "SKU_NOT_FOUND", null);
            // 金额只由服务端价格计算，客户端传入的 clientAmount 一律忽略（防篡改）
            BigDecimal amount = price.multiply(BigDecimal.valueOf(request.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            String orderNo = "O" + sequence.incrementAndGet();
            orders.put(orderNo, new StoredOrder(orderNo, request.sku(), request.quantity(), amount));
            ApiResponse response = new ApiResponse(201, "CREATED", orderNo + "|" + fingerprint);
            requests.put(request.requestId(), response);
            return response;
        }
    }

    public static void main(String[] args) {
        OrderApi api = new OrderApi();

        // 校验：缺失/非法参数返回明确错误码
        check(api.create(new CreateOrderRequest(null, "book", 1, null)).code().equals("INVALID_REQUEST_ID"),
                "缺 requestId 应拒绝");
        check(api.create(new CreateOrderRequest("r1", "book", 0, null)).code().equals("INVALID_QUANTITY"),
                "数量 0 应拒绝");
        check(api.create(new CreateOrderRequest("r1", "book", 6, null)).code().equals("INVALID_QUANTITY"),
                "数量 6 应拒绝");
        check(api.create(new CreateOrderRequest("r1", "unknown", 1, null)).code().equals("SKU_NOT_FOUND"),
                "未知 SKU 应返回 404");

        // 不信任客户端金额：客户端声明 0.01，服务端仍按价格计算
        ApiResponse first = api.create(new CreateOrderRequest("r1", "book", 2, new BigDecimal("0.01")));
        check(first.status() == 201 && first.data().startsWith("O1|"), "创建失败: " + first);
        StoredOrder stored = api.orders.get("O1");
        check(stored.amount().compareTo(new BigDecimal("79.80")) == 0,
                "金额应服务端计算，got " + stored.amount());

        // 同一 requestId 同参数：回放原结果，不新增订单
        ApiResponse replay = api.create(new CreateOrderRequest("r1", "book", 2, new BigDecimal("0.01")));
        check(replay.status() == 201 && replay.data().equals(first.data()), "重放应返回原结果");
        check(api.orders.size() == 1, "重放不应新增订单");

        // 同一 requestId 不同参数：冲突，不能当作成功
        ApiResponse conflict = api.create(new CreateOrderRequest("r1", "book", 3, null));
        check(conflict.status() == 409 && conflict.code().equals("REQUEST_CONFLICT"), "指纹冲突应 409");

        // 幂等键与业务结果一致：不同 requestId 产生不同订单
        ApiResponse second = api.create(new CreateOrderRequest("r2", "pen", 3, null));
        check(second.status() == 201 && second.data().startsWith("O2|"), "第二笔订单失败");
        check(api.orders.get("O2").amount().compareTo(new BigDecimal("10.50")) == 0, "第二笔金额错误");

        System.out.println("PASS ApiDemo: server-side amount, validation codes, request fingerprint, replay/conflict");
    }
}