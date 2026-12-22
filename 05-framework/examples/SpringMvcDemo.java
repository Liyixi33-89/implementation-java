import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SpringMvcDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Request(String method, String path, Map<String, String> headers, Map<String, String> params) {}

    record Response(int status, String body) {}

    /** Filter：最外层，包裹整个请求；可修改请求/响应，可在链前后做事。 */
    interface Filter {
        void doFilter(Request request, Chain chain, Response[] holder);
        interface Chain { void proceed(Request request, Response[] holder); }
    }

    /** HandlerInterceptor：在 DispatcherServlet 内部，preHandle → 控制器 → postHandle → afterCompletion。 */
    interface HandlerInterceptor {
        default boolean preHandle(Request request) { return true; }
        default void postHandle(Request request, Response response) { }
        default void afterCompletion(Request request, Exception ex) { }
    }

    record Handler(String name, java.util.function.Function<Request, Response> action) {}

    /** 迷你 DispatcherServlet：匹配 handler → 执行拦截器链 → 调用 handler → 渲染。 */
    static final class DispatcherServlet {
        final Map<String, Handler> handlers = new HashMap<>();
        final List<HandlerInterceptor> interceptors = new ArrayList<>();
        final List<String> trace = new ArrayList<>();

        void register(String path, Handler handler) { handlers.put(path, handler); }

        Response dispatch(Request request) {
            Handler handler = handlers.get(request.path());
            if (handler == null) return new Response(404, "NOT_FOUND");
            for (HandlerInterceptor interceptor : interceptors) {
                if (!interceptor.preHandle(request)) {
                    trace.add("preHandle rejected");
                    return new Response(403, "FORBIDDEN");
                }
            }
            Response response;
            try {
                response = handler.action().apply(request);
            } catch (RuntimeException error) {
                for (HandlerInterceptor interceptor : interceptors) interceptor.afterCompletion(request, error);
                trace.add("exception handler: " + error.getClass().getSimpleName());
                return new Response(500, "INTERNAL_ERROR");
            }
            for (HandlerInterceptor interceptor : interceptors) interceptor.postHandle(request, response);
            for (HandlerInterceptor interceptor : interceptors) interceptor.afterCompletion(request, null);
            trace.add("handler: " + handler.name());
            return response;
        }
    }

    public static void main(String[] args) {
        DispatcherServlet servlet = new DispatcherServlet();
        servlet.register("/orders", new Handler("listOrders", request -> {
            String page = request.params().getOrDefault("page", "1");
            if (!page.matches("\\d+")) return new Response(400, "INVALID_PAGE");
            return new Response(200, "orders page=" + page);
        }));
        servlet.register("/orders/fail", new Handler("fail", request -> {
            throw new IllegalStateException("boom");
        }));

        List<String> interceptorEvents = new ArrayList<>();
        servlet.interceptors.add(new HandlerInterceptor() {
            @Override public boolean preHandle(Request request) {
                interceptorEvents.add("pre:" + request.path());
                return request.headers().containsKey("X-User");
            }
            @Override public void postHandle(Request request, Response response) {
                interceptorEvents.add("post:" + response.status());
            }
            @Override public void afterCompletion(Request request, Exception ex) {
                interceptorEvents.add("after:" + (ex == null ? "ok" : ex.getClass().getSimpleName()));
            }
        });

        // 1) 正常请求：pre → handler → post → after 顺序
        Response ok = servlet.dispatch(new Request("GET", "/orders",
                Map.of("X-User", "alice"), Map.of("page", "2")));
        check(ok.status() == 200 && ok.body().contains("page=2"), "正常请求结果错误: " + ok);
        check(interceptorEvents.equals(List.of("pre:/orders", "post:200", "after:ok")),
                "拦截器顺序错误: " + interceptorEvents);

        // 2) preHandle 返回 false：请求被拦截，不调用 handler
        interceptorEvents.clear();
        Response forbidden = servlet.dispatch(new Request("GET", "/orders", Map.of(), Map.of()));
        check(forbidden.status() == 403 && forbidden.body().equals("FORBIDDEN"), "preHandle 拒绝应 403");
        check(interceptorEvents.equals(List.of("pre:/orders")), "被拦截后不应走 post/after: " + interceptorEvents);

        // 3) 路径不存在：404，不进入拦截器
        interceptorEvents.clear();
        Response notFound = servlet.dispatch(new Request("GET", "/nope", Map.of("X-User", "alice"), Map.of()));
        check(notFound.status() == 404, "未注册路径应 404");
        check(interceptorEvents.isEmpty(), "404 不应触发拦截器: " + interceptorEvents);

        // 4) 异常：afterCompletion 收到异常，全局处理器返回 500（不泄露堆栈）
        interceptorEvents.clear();
        Response error = servlet.dispatch(new Request("GET", "/orders/fail", Map.of("X-User", "alice"), Map.of()));
        check(error.status() == 500 && error.body().equals("INTERNAL_ERROR"), "异常应 500: " + error);
        check(interceptorEvents.contains("after:IllegalStateException"), "afterCompletion 应收到异常: " + interceptorEvents);
        check(servlet.trace.stream().anyMatch(t -> t.startsWith("exception handler")), "应有全局异常处理记录");

        // 5) 参数解析失败：handler 返回 400
        Response bad = servlet.dispatch(new Request("GET", "/orders",
                Map.of("X-User", "alice"), Map.of("page", "abc")));
        check(bad.status() == 400, "非法参数应 400");

        // 6) 请求-响应模型：同一请求可经多个拦截器（扩展）
        check(servlet.handlers.containsKey("/orders"), "handler 注册表");

        System.out.println("PASS SpringMvcDemo: pre/post/after order, 403 short-circuit, 404, exception handler, 400");
    }
}