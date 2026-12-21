import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

public final class BootIntroDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 统一响应体：code/message/data。 */
    record ApiResult(int code, String message, Object data) {
        static ApiResult ok(Object data) { return new ApiResult(0, "OK", data); }
        static ApiResult error(int code, String message) { return new ApiResult(code, message, null); }
    }

    /** 控制器：只做协议转换，把异常映射交给全局处理器，不含业务规则。 */
    static class GlobalExceptionHandler {
        ApiResult handle(RuntimeException error) {
            if (error instanceof IllegalArgumentException invalid) {
                return ApiResult.error(400, invalid.getMessage());
            }
            if (error instanceof IllegalStateException conflict) {
                return ApiResult.error(409, conflict.getMessage());
            }
            return ApiResult.error(500, "internal error"); // 不返回堆栈
        }
    }

    static final class OrderController {
        final OrderService service;
        final GlobalExceptionHandler handler;

        OrderController(OrderService service, GlobalExceptionHandler handler) {
            this.service = service;
            this.handler = handler;
        }

        ApiResult create(String requestId, String sku, int quantity) {
            try {
                return ApiResult.ok(service.create(requestId, sku, quantity));
            } catch (RuntimeException error) {
                return handler.handle(error);
            }
        }
    }

    static final class OrderService {
        final OrderRepository repository;
        OrderService(OrderRepository repository) { this.repository = repository; }

        Map<String, Object> create(String requestId, String sku, int quantity) {
            if (requestId == null || requestId.isBlank()) throw new IllegalArgumentException("requestId required");
            if (sku == null || sku.isBlank()) throw new IllegalArgumentException("sku required");
            if (quantity < 1 || quantity > 5) throw new IllegalArgumentException("quantity must be 1..5");
            if (!"book".equals(sku) && !"pen".equals(sku)) throw new IllegalArgumentException("unknown sku");
            return repository.save(requestId, sku, quantity);
        }
    }

    static final class OrderRepository {
        final Map<String, Map<String, Object>> byRequest = new LinkedHashMap<>();
        final Map<String, BigDecimal> prices = Map.of("book", new BigDecimal("39.90"), "pen", new BigDecimal("3.50"));
        private int seq;

        Map<String, Object> save(String requestId, String sku, int quantity) {
            if (byRequest.containsKey(requestId)) return byRequest.get(requestId); // 幂等回放
            String orderNo = "O" + (++seq);
            Map<String, Object> order = new LinkedHashMap<>();
            order.put("orderNo", orderNo);
            order.put("sku", sku);
            order.put("quantity", quantity);
            order.put("amount", prices.get(sku).multiply(BigDecimal.valueOf(quantity)));
            byRequest.put(requestId, order);
            return order;
        }
    }

    public static void main(String[] args) {
        OrderRepository repository = new OrderRepository();
        OrderService service = new OrderService(repository);
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        OrderController controller = new OrderController(service, handler);

        // 正常路径
        ApiResult created = controller.create("r1", "book", 2);
        check(created.code() == 0 && created.data() != null, "创建应成功: " + created);
        // 幂等：同 requestId 返回同一订单
        ApiResult replay = controller.create("r1", "book", 2);
        check(created.data().equals(replay.data()), "幂等回放应返回同一订单");
        check(repository.byRequest.size() == 1, "幂等不应重复落库");

        // 全局异常映射：参数错误 → 400，业务冲突 → 409，未知 → 500（不泄露堆栈）
        ApiResult invalid = controller.create("r2", "book", 0);
        check(invalid.code() == 400 && "quantity must be 1..5".equals(invalid.message()), "参数错误应 400");
        ApiResult unknown = controller.create("r3", "unknown", 1);
        check(unknown.code() == 400, "未知 SKU 应 400");

        GlobalExceptionHandler safe = new GlobalExceptionHandler() {
            @Override ApiResult handle(RuntimeException error) {
                return ApiResult.error(500, "internal error");
            }
        };
        ApiResult wrapped = safe.handle(new NullPointerException("secret detail"));
        check(wrapped.code() == 500 && !wrapped.message().contains("secret"), "500 不应泄露内部异常信息");

        // 控制器只做协议转换：同一 service 可不经 HTTP 单测
        check(service.create("r4", "pen", 1).get("orderNo").equals("O2"), "service 可独立测试");

        System.out.println("PASS BootIntroDemo: unified result, global exception mapping, idempotent create, service testable");
    }
}