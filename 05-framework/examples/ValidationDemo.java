import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class ValidationDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Error(String field, String code, String message) {}

    /** 分组校验：create 组校验全部，update 组只校验允许修改的字段。 */
    interface Group {}

    interface Create extends Group {}

    interface Update extends Group {}

    static final class Validator {
        final List<Error> errors = new ArrayList<>();
        final Pattern phone = Pattern.compile("^1[3-9]\\d{9}$");

        /** 嵌套校验：address 对象内部字段也要校验。 */
        void validate(Object target, List<Class<?>> groups) {
            if (target instanceof CreateOrderRequest request) validateRequest(request, groups);
            else if (target instanceof Address address) validateAddress(address);
            else throw new IllegalArgumentException("unsupported type: " + target);
        }

        void validateRequest(CreateOrderRequest request, List<Class<?>> groups) {
            boolean create = groups.contains(Create.class);
            boolean update = groups.contains(Update.class);
            if (create && (request.requestId() == null || request.requestId().isBlank())) {
                errors.add(new Error("requestId", "REQUIRED", "requestId 不能为空"));
            }
            if (request.sku() == null || request.sku().isBlank()) {
                errors.add(new Error("sku", "REQUIRED", "sku 不能为空"));
            }
            if (create && (request.quantity() < 1 || request.quantity() > 5)) {
                errors.add(new Error("quantity", "RANGE", "quantity 必须在 1..5"));
            }
            if (update && (request.quantity() < 0 || request.quantity() > 10)) {
                errors.add(new Error("quantity", "RANGE", "quantity 必须在 0..10"));
            }
            if (request.phone() != null && !phone.matcher(request.phone()).matches()) {
                errors.add(new Error("phone", "PATTERN", "手机号格式错误"));
            }
            if (request.address() != null) validateAddress(request.address());
        }

        void validateAddress(Address address) {
            if (address.city() == null || address.city().isBlank()) {
                errors.add(new Error("address.city", "REQUIRED", "城市不能为空"));
            }
            if (address.zip() != null && !address.zip().matches("\\d{6}")) {
                errors.add(new Error("address.zip", "PATTERN", "邮编必须是 6 位数字"));
            }
        }
    }

    record Address(String city, String zip) {}

    record CreateOrderRequest(String requestId, String sku, int quantity, String phone, Address address) {}

    /** 业务校验：跨字段规则，框架校验之外。 */
    static List<Error> businessRules(CreateOrderRequest request, int stock) {
        List<Error> errors = new ArrayList<>();
        if (request.quantity() > stock) {
            errors.add(new Error("quantity", "OUT_OF_STOCK", "库存不足"));
        }
        if (request.quantity() > 0 && request.sku() != null && request.sku().equals("book")
                && request.quantity() > 3) {
            errors.add(new Error("quantity", "LIMIT", "图书每人限购 3 件"));
        }
        return errors;
    }

    public static void main(String[] args) {
        // 1) 合法请求：无错误
        Validator validator = new Validator();
        validator.validate(new CreateOrderRequest("r1", "book", 2, "13812345678",
                new Address("北京", "100000")), List.of(Create.class));
        check(validator.errors.isEmpty(), "合法请求不应有错误: " + validator.errors);

        // 2) 多字段同时错误：全部收集，不只报第一个
        Validator multi = new Validator();
        multi.validate(new CreateOrderRequest("", "", 0, "12345", new Address("", "abc")),
                List.of(Create.class));
        check(multi.errors.size() == 6, "应收集 6 个错误（requestId/sku/quantity/phone/address.city/address.zip）: " + multi.errors);
        check(multi.errors.stream().anyMatch(e -> e.field().equals("requestId") && e.code().equals("REQUIRED")),
                "应报 requestId 必填");
        check(multi.errors.stream().anyMatch(e -> e.field().equals("quantity") && e.code().equals("RANGE")),
                "应报 quantity 范围");
        check(multi.errors.stream().anyMatch(e -> e.field().equals("phone") && e.code().equals("PATTERN")),
                "应报手机号格式");
        check(multi.errors.stream().anyMatch(e -> e.field().equals("address.city")),
                "嵌套字段应报错");
        check(multi.errors.stream().anyMatch(e -> e.field().equals("address.zip")),
                "嵌套 zip 应报错");

        // 3) 分组校验：create 组校验 requestId/quantity 1..5；update 组不校验 requestId，quantity 0..10
        Validator createGroup = new Validator();
        createGroup.validate(new CreateOrderRequest(null, "book", 0, null, null), List.of(Create.class));
        check(createGroup.errors.stream().anyMatch(e -> e.field().equals("requestId")), "create 组应校验 requestId");
        check(createGroup.errors.stream().anyMatch(e -> e.field().equals("quantity")), "create 组应校验 quantity");

        Validator updateGroup = new Validator();
        updateGroup.validate(new CreateOrderRequest(null, "book", 8, null, null), List.of(Update.class));
        check(updateGroup.errors.isEmpty(), "update 组不校验 requestId 且 quantity 8 合法: " + updateGroup.errors);
        Validator updateInvalid = new Validator();
        updateInvalid.validate(new CreateOrderRequest(null, "book", 11, null, null), List.of(Update.class));
        check(updateInvalid.errors.stream().anyMatch(e -> e.field().equals("quantity")), "update 组 quantity 11 应报错");

        // 4) 自定义正则：手机号
        Validator phoneValidator = new Validator();
        phoneValidator.validate(new CreateOrderRequest("r1", "book", 1, "23812345678", null), List.of(Create.class));
        check(phoneValidator.errors.stream().anyMatch(e -> e.code().equals("PATTERN")), "非 1 开头应拒绝");

        // 5) 业务规则：跨字段（库存、限购），与框架校验分开
        List<Error> stockErrors = businessRules(new CreateOrderRequest("r1", "book", 4, null, null), 100);
        check(stockErrors.size() == 1 && stockErrors.get(0).code().equals("LIMIT"), "图书限购 3 件: " + stockErrors);
        List<Error> outOfStock = businessRules(new CreateOrderRequest("r1", "pen", 4, null, null), 2);
        check(outOfStock.size() == 1 && outOfStock.get(0).code().equals("OUT_OF_STOCK"), "库存不足应报错: " + outOfStock);

        // 6) 校验失败时的响应：字段级错误列表（不进入业务）
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("code", "VALIDATION_FAILED");
        response.put("errors", createGroup.errors);
        check("VALIDATION_FAILED".equals(response.get("code")) && response.get("errors") instanceof List,
                "错误响应结构");

        System.out.println("PASS ValidationDemo: required/range/pattern, nested, groups, business rules");
    }
}