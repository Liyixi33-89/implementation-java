package task;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import task.TaskModels.*;

import static task.TaskModels.check;
import static task.TaskModels.viewOf;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 任务调度 HTTP 管理端点（JDK HttpServer + 有界线程池）：
 * - POST /tasks              注册任务（taskId/handler/maxRetries/timeoutMs/retryBackoffMs）
 * - GET  /tasks/{id}         查询任务状态
 * - POST /tasks/{id}/cancel  取消任务
 * - GET  /tasks              列出全部任务
 */
public final class TaskHttpServer implements AutoCloseable {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern INT_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");

    private final TaskSchedulerApi scheduler;
    private final HttpServer server;
    private final ExecutorService workers;
    private final boolean ownsScheduler;

    /** scheduler 为端口类型：WAL 替身或真实 MySQL 实现都可直接接入 HTTP 管理端。 */
    public TaskHttpServer(TaskSchedulerApi scheduler, int port, int maxThreads, int queueCapacity) throws IOException {
        this(scheduler, port, maxThreads, queueCapacity, false);
    }

    /**
     * @param ownsScheduler close() 时是否同时关闭调度器（传入自建的 MysqlTaskScheduler 时置 true，
     *                      避免入口进程退出后 JDBC 连接泄漏）
     */
    public TaskHttpServer(TaskSchedulerApi scheduler, int port, int maxThreads, int queueCapacity,
                          boolean ownsScheduler) throws IOException {
        this.scheduler = scheduler;
        this.ownsScheduler = ownsScheduler;
        this.workers = new ThreadPoolExecutor(Math.min(4, maxThreads), maxThreads, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), new ThreadPoolExecutor.AbortPolicy());
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 128);
        this.server.setExecutor(workers);
        this.server.createContext("/tasks", this::handleTasks);
    }

    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
        try { workers.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        if (ownsScheduler && scheduler instanceof AutoCloseable closeable) {
            try { closeable.close(); } catch (Exception ignored) { }
        }
    }

    private void handleTasks(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("POST".equals(method) && "/tasks".equals(path)) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> fields = parseFlatJson(body);
                String taskId = fields.get("taskId");
                String handler = fields.getOrDefault("handler", "default");
                int maxRetries = parseInt(fields.get("maxRetries"), 0);
                long timeoutMs = parseInt(fields.get("timeoutMs"), 30_000);
                long backoff = parseInt(fields.get("retryBackoffMs"), 0);
                if (taskId == null || taskId.isBlank()) {
                    send(exchange, 400, "{\"code\":\"VALIDATION_ERROR\",\"message\":\"taskId 不能为空\"}");
                    return;
                }
                try {
                    Task t = scheduler.register(new TaskSpec(taskId, handler, maxRetries, timeoutMs, backoff));
                    send(exchange, 201, viewJson(viewOf(t)));
                } catch (IllegalStateException conflict) {
                    send(exchange, 409, "{\"code\":\"TASK_CONFLICT\",\"message\":\"" + esc(conflict.getMessage()) + "\"}");
                }
                return;
            }
            if (path.startsWith("/tasks/")) {
                String rest = path.substring("/tasks/".length());
                if ("GET".equals(method) && !rest.contains("/")) {
                    try {
                        send(exchange, 200, viewJson(scheduler.get(rest)));
                    } catch (IllegalStateException notFound) {
                        send(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
                    }
                    return;
                }
                if ("POST".equals(method) && rest.endsWith("/cancel")) {
                    String taskId = rest.substring(0, rest.length() - "/cancel".length());
                    try {
                        boolean cancelled = scheduler.cancel(taskId, System.currentTimeMillis());
                        send(exchange, cancelled ? 200 : 409,
                                "{\"taskId\":\"" + esc(taskId) + "\",\"cancelled\":" + cancelled + "}");
                    } catch (IllegalStateException notFound) {
                        send(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
                    }
                    return;
                }
            }
            if ("GET".equals(method) && "/tasks".equals(path)) {
                StringBuilder sb = new StringBuilder("[");
                boolean first = true;
                for (TaskView v : scheduler.list()) {
                    if (!first) sb.append(',');
                    sb.append(viewJson(v));
                    first = false;
                }
                sb.append(']');
                send(exchange, 200, sb.toString());
                return;
            }
            send(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
        } catch (RuntimeException e) {
            send(exchange, 500, "{\"code\":\"INTERNAL_ERROR\",\"message\":\"" + esc(e.getMessage()) + "\"}");
        }
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String viewJson(TaskView v) {
        return "{\"taskId\":\"" + esc(v.taskId()) + "\",\"status\":\"" + v.status() + "\",\"leaseToken\":" + v.leaseToken()
                + ",\"owner\":\"" + esc(v.owner() == null ? "" : v.owner()) + "\",\"attempts\":" + v.attempts()
                + ",\"lastError\":\"" + esc(v.lastError() == null ? "" : v.lastError())
                + "\",\"result\":\"" + esc(v.result() == null ? "" : v.result()) + "\"}";
    }

    private static Map<String, String> parseFlatJson(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body == null) return map;
        Matcher ms = STRING_FIELD.matcher(body);
        while (ms.find()) map.put(ms.group(1), ms.group(2));
        Matcher mi = INT_FIELD.matcher(body);
        while (mi.find()) map.put(mi.group(1), mi.group(2));
        return map;
    }

    private static int parseInt(String value, int fallback) {
        if (value == null) return fallback;
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { return fallback; }
    }

    private static String esc(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }

    public static void main(String[] args) throws Exception {
        if ("mysql".equalsIgnoreCase(backend())) {
            runMysql();
            return;
        }
        Path dir = Files.createTempDirectory("task-http-");
        try {
            TaskSchedulerApi scheduler = new TaskScheduler(dir.resolve("tasks.wal"));
            TaskRegistry registry = TaskWorker.defaultRegistry(Map.of(
                    "ok", task -> ExecutionResult.ok("done-" + task.spec.taskId()),
                    "flaky", task -> task.attempts < 2 ? ExecutionResult.retryable("boom") : ExecutionResult.ok("recovered")));
            TaskWorker worker = new TaskWorker(scheduler, registry, "w1");

            try (TaskHttpServer http = new TaskHttpServer(scheduler, 0, 16, 128)) {
                http.start();
                String base = "http://127.0.0.1:" + http.port();
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

                // 1) 注册任务 201；重复注册幂等；同 ID 不同 spec 409
                HttpResponse<String> r1 = post(client, base + "/tasks",
                        "{\"taskId\":\"t1\",\"handler\":\"ok\",\"maxRetries\":1,\"timeoutMs\":5000}");
                check(r1.statusCode() == 201 && r1.body().contains("PENDING"), "注册应 201 PENDING: " + r1.body());
                HttpResponse<String> r1again = post(client, base + "/tasks",
                        "{\"taskId\":\"t1\",\"handler\":\"ok\",\"maxRetries\":1,\"timeoutMs\":5000}");
                check(r1again.statusCode() == 201, "同 spec 重复注册应幂等 201: " + r1again.body());
                HttpResponse<String> conflict = post(client, base + "/tasks",
                        "{\"taskId\":\"t1\",\"handler\":\"ok\",\"maxRetries\":9,\"timeoutMs\":5000}");
                check(conflict.statusCode() == 409 && conflict.body().contains("TASK_CONFLICT"), "同 ID 异 spec 应 409: " + conflict.body());
                HttpResponse<String> bad = post(client, base + "/tasks", "{\"handler\":\"ok\"}");
                check(bad.statusCode() == 400, "缺 taskId 应 400: " + bad.statusCode());

                // 2) 查询 200 / 不存在 404
                HttpResponse<String> view = get(client, base + "/tasks/t1");
                check(view.statusCode() == 200 && view.body().contains("PENDING"), "查询应 200: " + view.body());
                HttpResponse<String> missing = get(client, base + "/tasks/nope");
                check(missing.statusCode() == 404, "不存在应 404");

                // 3) worker 执行成功
                worker.pollOnce(1000);
                HttpResponse<String> after = get(client, base + "/tasks/t1");
                check(after.body().contains("SUCCEEDED") && after.body().contains("done-t1"), "执行后应 SUCCEEDED: " + after.body());

                // 4) 可重试任务：重试一次后成功
                post(client, base + "/tasks",
                        "{\"taskId\":\"t2\",\"handler\":\"flaky\",\"maxRetries\":2,\"timeoutMs\":5000,\"retryBackoffMs\":0}");
                worker.pollOnce(2000);
                check(get(client, base + "/tasks/t2").body().contains("FAILED"), "首次失败应 FAILED");
                worker.pollOnce(2001);
                check(get(client, base + "/tasks/t2").body().contains("SUCCEEDED"), "重试应成功");

                // 5) 取消：PENDING 可取消；终态不可取消（409）
                post(client, base + "/tasks", "{\"taskId\":\"t3\",\"handler\":\"ok\",\"maxRetries\":0,\"timeoutMs\":5000}");
                HttpResponse<String> cancel = post(client, base + "/tasks/t3/cancel", "");
                check(cancel.statusCode() == 200 && cancel.body().contains("\"cancelled\":true"), "PENDING 应可取消: " + cancel.body());
                HttpResponse<String> cancelAgain = post(client, base + "/tasks/t3/cancel", "");
                check(cancelAgain.statusCode() == 409, "已取消不可再取消: " + cancelAgain.statusCode());
                HttpResponse<String> cancelDone = post(client, base + "/tasks/t1/cancel", "");
                check(cancelDone.statusCode() == 409, "已成功不可取消");

                // 6) 列表 + 并发注册同名任务只创建一个
                ExecutorService pool = Executors.newFixedThreadPool(10);
                try {
                    CyclicBarrier barrier = new CyclicBarrier(10);
                    CountDownLatch latch = new CountDownLatch(10);
                    for (int i = 0; i < 10; i++) {
                        pool.submit(() -> {
                            try {
                                barrier.await(5, TimeUnit.SECONDS);
                                post(client, base + "/tasks", "{\"taskId\":\"race\",\"handler\":\"ok\",\"maxRetries\":0,\"timeoutMs\":5000}");
                            } catch (Exception ignored) {
                            } finally {
                                latch.countDown();
                            }
                        });
                    }
                    check(latch.await(10, TimeUnit.SECONDS), "并发注册超时");
                } finally {
                    pool.shutdownNow();
                    pool.awaitTermination(5, TimeUnit.SECONDS);
                }
                int raceCount = 0;
                for (TaskView v : scheduler.list()) if (v.taskId().equals("race")) raceCount++;
                check(raceCount == 1, "并发注册同名任务应只创建 1 个: " + raceCount);

                // 7) 租约过期抢占：旧 token 提交被拒（独立调度器避免抢到其它 PENDING 任务）
                TaskScheduler leaseScheduler = new TaskScheduler(dir.resolve("lease.wal"));
                leaseScheduler.register(new TaskSpec("t4", "ok", 1, 1000, 0));
                Task claimedOld = leaseScheduler.claim("w-old", 10_000);
                check(claimedOld != null && claimedOld.spec.taskId().equals("t4"), "w-old 应抢到 t4");
                Task claimedNew = leaseScheduler.claim("w-new", 11_001); // 过期后可抢占
                check(claimedNew != null && claimedNew.leaseToken > claimedOld.leaseToken, "过期后应可被新 worker 抢占且 token 递增");
                check(!leaseScheduler.complete("t4", claimedOld.leaseToken, "stale", 11_002), "旧 token 提交应被拒绝");
                check(leaseScheduler.complete("t4", claimedNew.leaseToken, "fresh", 11_002), "新 token 提交应成功");

                HttpResponse<String> list = get(client, base + "/tasks");
                check(list.body().contains("t1") && list.body().contains("race"), "列表应包含主调度器注册的任务");
            }
            System.out.println("PASS task.TaskHttpServer: register/conflict/get/cancel/race, lease expiry and fake token rejection");
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    /** 后端选择：-Dtask.http.backend=mysql 或 TASK_HTTP_BACKEND=mysql，默认 WAL 演示。 */
    private static String backend() {
        return System.getProperty("task.http.backend",
                System.getenv().getOrDefault("TASK_HTTP_BACKEND", "wal"));
    }

    /** MySQL 真实后端：HTTP 注册/查询/取消与 Worker 执行共用同一个 MysqlTaskScheduler 数据源。 */
    private static void runMysql() throws Exception {
        String p = "http-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "-";
        try (MysqlTaskScheduler scheduler = new MysqlTaskScheduler();
             TaskHttpServer http = new TaskHttpServer(scheduler, 0, 16, 128, true)) {
            TaskRegistry registry = TaskWorker.defaultRegistry(Map.of(
                    "ok", task -> ExecutionResult.ok("done-" + task.spec.taskId())));
            TaskWorker worker = new TaskWorker(scheduler, registry, "mysql-http-worker");
            http.start();
            String base = "http://127.0.0.1:" + http.port();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String okId = p + "ok";
            String cancelId = p + "cancel";
            try {
                HttpResponse<String> r1 = post(client, base + "/tasks",
                        "{\"taskId\":\"" + okId + "\",\"handler\":\"ok\",\"maxRetries\":1,\"timeoutMs\":5000}");
                check(r1.statusCode() == 201 && r1.body().contains("PENDING"), "MySQL 后端注册应 201: " + r1.body());
                check(scheduler.get(okId).status() == TaskStatus.PENDING, "注册后 MySQL 中应为 PENDING");
                // 幂等 + 冲突
                HttpResponse<String> again = post(client, base + "/tasks",
                        "{\"taskId\":\"" + okId + "\",\"handler\":\"ok\",\"maxRetries\":1,\"timeoutMs\":5000}");
                check(again.statusCode() == 201, "同 spec 重复注册应幂等 201: " + again.body());
                HttpResponse<String> conflict = post(client, base + "/tasks",
                        "{\"taskId\":\"" + okId + "\",\"handler\":\"ok\",\"maxRetries\":9,\"timeoutMs\":5000}");
                check(conflict.statusCode() == 409 && conflict.body().contains("TASK_CONFLICT"),
                        "同 ID 异 spec 应 409: " + conflict.body());
                // Worker 执行 → 结果写回同一 MySQL 数据源
                TaskView executed = worker.pollOnce(System.currentTimeMillis());
                check(executed != null && okId.equals(executed.taskId()) && executed.status() == TaskStatus.SUCCEEDED,
                        "Worker 应执行 MySQL 领取的任务: " + executed);
                HttpResponse<String> after = get(client, base + "/tasks/" + okId);
                check(after.statusCode() == 200 && after.body().contains("SUCCEEDED")
                        && after.body().contains("done-" + okId), "HTTP 查询应看到 Worker 提交结果: " + after.body());
                // 取消走同一数据源
                post(client, base + "/tasks",
                        "{\"taskId\":\"" + cancelId + "\",\"handler\":\"ok\",\"maxRetries\":0,\"timeoutMs\":5000}");
                HttpResponse<String> cancel = post(client, base + "/tasks/" + cancelId + "/cancel", "");
                check(cancel.statusCode() == 200 && cancel.body().contains("\"cancelled\":true"),
                        "PENDING 应可取消: " + cancel.body());
                check(scheduler.get(cancelId).status() == TaskStatus.CANCELLED, "MySQL 中应为 CANCELLED");
                HttpResponse<String> cancelAgain = post(client, base + "/tasks/" + cancelId + "/cancel", "");
                check(cancelAgain.statusCode() == 409, "已取消不可再取消");
                // 列表来自同一 MySQL 数据源
                HttpResponse<String> list = get(client, base + "/tasks");
                check(list.statusCode() == 200 && list.body().contains(okId), "列表应包含注册任务");
                System.out.println("PASS task.TaskHttpServer(mysql): HTTP register/query/cancel + Worker execute share one MysqlTaskScheduler");
            } finally {
                scheduler.deleteTasksWithPrefix(p);
            }
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body)).build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
