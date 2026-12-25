package seckill;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量服务注册中心（服务发现 + 健康检查驱动摘除/恢复）：
 *
 * 端点：
 *   POST /registry/register   {id, host, port}   注册节点
 *   POST /registry/heartbeat  {id}               心跳续约（可选；主路径是健康检查）
 *   POST /registry/deregister {id}               主动下线
 *   GET  /registry/nodes                          只返回健康节点（DOWN 节点不返回）
 *
 * 健康检查：后台定时 GET 各节点的 /health；连接失败或非 200 → 标记 DOWN，恢复后自动回 UP。
 * 这样负载均衡/服务发现只把流量发给健康实例（配合 SeckillHttpServer 的 /health）。
 */
public final class ServiceRegistry implements AutoCloseable {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern INT_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");

    public static final class Node {
        public final String id;
        public final String host;
        public final int port;
        public volatile boolean healthy = true;
        public volatile int consecutiveFailures;
        public volatile long lastProbeAtMs;

        Node(String id, String host, int port) {
            this.id = id;
            this.host = host;
            this.port = port;
        }

        public String baseUrl() { return "http://" + host + ":" + port; }
    }

    private final HttpServer server;
    private final ExecutorService workers;
    private final ScheduledExecutorService healthChecker;
    private final Map<String, Node> nodes = new ConcurrentHashMap<>();
    private final int failureThreshold;
    private volatile long probeIntervalMs = 300;
    /** 对等注册中心地址（如 http://127.0.0.1:8081）用于注册/下线同步，实现注册中心多实例高可用。 */
    private volatile String[] peers = new String[0];
    /** 可选：节点快照文件（注册中心重启后不丢节点，避免全量服务发现空窗）。 */
    private volatile java.nio.file.Path snapshotFile;
    /** 可选：节点存储（本地文件 / MySQL），setNodeStore 或 setSnapshotFile 时设置。 */
    private volatile RegistryNodeStore nodeStore;

    public ServiceRegistry(int port) throws IOException {
        this(port, 1);
    }

    public ServiceRegistry(int port, int failureThreshold) throws IOException {
        this.failureThreshold = Math.max(1, failureThreshold);
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 64);
        this.workers = Executors.newFixedThreadPool(4);
        this.server.setExecutor(workers);
        this.server.createContext("/registry/register", this::handleRegister);
        this.server.createContext("/registry/heartbeat", this::handleHeartbeat);
        this.server.createContext("/registry/deregister", this::handleDeregister);
        this.server.createContext("/registry/nodes", this::handleNodes);
        this.server.createContext("/registry/all", this::handleAll);
        this.server.createContext("/registry/watch", this::handleWatch);
        this.healthChecker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "registry-health-checker");
            t.setDaemon(true);
            return t;
        });
    }

    /** 节点快照持久化：注册/下线后写盘；构造时若文件存在则加载（注册中心重启恢复服务列表）。 */
    public void setSnapshotFile(java.nio.file.Path file) {
        this.snapshotFile = file;
        this.nodeStore = new FileRegistryNodeStore(file);
        loadSnapshot();
    }

    /** 注入节点存储（如 MysqlRegistryNodeStore 把注册中心节点落到 MySQL）。 */
    public void setNodeStore(RegistryNodeStore store) {
        this.nodeStore = store;
        loadSnapshot();
    }

    public RegistryNodeStore nodeStore() { return nodeStore; }

    private synchronized void saveSnapshot() {
        if (nodeStore != null) {
            List<RegistryNodeStore.Entry> entries = new ArrayList<>();
            for (Node n : nodes.values()) entries.add(new RegistryNodeStore.Entry(n.id, n.host, n.port));
            nodeStore.save(entries);
            return;
        }
        java.nio.file.Path f = snapshotFile;
        if (f == null) return;
        try {
            if (f.getParent() != null) java.nio.file.Files.createDirectories(f.getParent());
            StringBuilder sb = new StringBuilder();
            for (Node n : nodes.values()) sb.append(n.id).append('\t').append(n.host).append('\t').append(n.port).append('\n');
            java.nio.file.Files.writeString(f, sb.toString());
        } catch (java.io.IOException ignored) {
            // 快照写失败不影响内存服务发现（仅记录不到磁盘）
        }
    }

    private synchronized void loadSnapshot() {
        if (nodeStore != null) {
            for (RegistryNodeStore.Entry n : nodeStore.load()) {
                nodes.putIfAbsent(n.id(), new Node(n.id(), n.host(), n.port()));
            }
            return;
        }
        java.nio.file.Path f = snapshotFile;
        if (f == null || !java.nio.file.Files.exists(f)) return;
        try {
            for (String line : java.nio.file.Files.readAllLines(f)) {
                if (line.isBlank()) continue;
                String[] p = line.split("\t");
                if (p.length == 3) nodes.putIfAbsent(p[0], new Node(p[0], p[1], Integer.parseInt(p[2])));
            }
        } catch (Exception ignored) {
        }
    }

    /** 设置对等注册中心（注册/下线时异步转发，失败忽略——对等中心不可用不影响本地）。 */
    public void setPeers(String... peerBases) {
        this.peers = peerBases == null ? new String[0] : peerBases;
    }

    public String[] peers() { return peers; }

    public void start() {
        server.start();
        healthChecker.scheduleWithFixedDelay(this::probeAll, probeIntervalMs, probeIntervalMs, TimeUnit.MILLISECONDS);
    }

    public void setProbeIntervalMs(long ms) { this.probeIntervalMs = Math.max(50, ms); }

    public int port() { return server.getAddress().getPort(); }

    public List<Node> healthyNodes() {
        List<Node> list = new ArrayList<>();
        for (Node n : nodes.values()) if (n.healthy) list.add(n);
        list.sort((a, b) -> a.id.compareTo(b.id));
        return list;
    }

    public Node node(String id) { return nodes.get(id); }

    public void register(String id, String host, int port) {
        nodes.put(id, new Node(id, host, port));
        saveSnapshot();
        publishChange("REGISTER", id);
        syncToPeers("/registry/register", "{\"id\":\"" + esc(id) + "\",\"host\":\"" + esc(host)
                + "\",\"port\":" + port + "}");
    }

    public void deregister(String id) {
        nodes.remove(id);
        saveSnapshot();
        publishChange("DEREGISTER", id);
        syncToPeers("/registry/deregister", "{\"id\":\"" + esc(id) + "\"}");
    }

    /** 仅写本地（对等中心同步过来的请求用，避免 A↔B 互相转发形成环路）。 */
    private void putLocal(String id, String host, int port) {
        nodes.put(id, new Node(id, host, port));
        saveSnapshot();
        publishChange("REGISTER", id);
    }

    private void removeLocal(String id) {
        nodes.remove(id);
        saveSnapshot();
        publishChange("DEREGISTER", id);
    }

    /** 订阅者：每个连接一个 BlockingQueue（推送事件，替代客户端轮询 /registry/nodes）。 */
    private final List<java.util.concurrent.BlockingQueue<String>> watchers = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 推送事件（变更事件 + 当前健康节点快照）。type = REGISTER/DEREGISTER/HEALTH。 */
    private void publishChange(String type, String id) {
        if (watchers.isEmpty()) return;
        String event = "{\"type\":\"" + type + "\",\"id\":\"" + esc(id == null ? "" : id)
                + "\",\"nodes\":[" + nodesJson() + "]}";
        for (java.util.concurrent.BlockingQueue<String> q : watchers) {
            q.offer(event);
        }
    }

    private String nodesJson() {
        StringBuilder sb = new StringBuilder();
        List<Node> healthy = healthyNodes();
        for (int i = 0; i < healthy.size(); i++) {
            Node n = healthy.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(esc(n.id)).append("\",\"host\":\"").append(esc(n.host))
                    .append("\",\"port\":").append(n.port).append('}');
        }
        return sb.toString();
    }

    /** 注册/下线同步到对等注册中心；对等不可用不阻塞本地（高可用：写本地成功即可）。 */
    private void syncToPeers(String path, String payload) {
        String[] targets = peers;
        if (targets.length == 0) return;
        for (String base : targets) {
            try {
                HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(400)).build();
                c.send(HttpRequest.newBuilder(URI.create(base + path))
                                .header("X-Registry-Sync", "1")
                                .timeout(Duration.ofMillis(800))
                                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8)).build(),
                        HttpResponse.BodyHandlers.discarding());
            } catch (Exception ignored) {
                // 对等中心不可用：本地已成功，不做回滚（最终一致）
            }
        }
    }

    /** 全量节点（含 DOWN 状态），供对账/诊断；/registry/nodes 只返回健康节点。 */
    private void handleAll(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder("[");
        List<Node> all = new ArrayList<>(nodes.values());
        all.sort((a, b) -> a.id.compareTo(b.id));
        for (int i = 0; i < all.size(); i++) {
            Node n = all.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(esc(n.id)).append("\",\"host\":\"").append(esc(n.host))
                    .append("\",\"port\":").append(n.port).append(",\"healthy\":").append(n.healthy).append('}');
        }
        sb.append(']');
        send(ex, 200, sb.toString());
    }

    private void handleRegister(HttpExchange ex) throws IOException {
        try {
            Map<String, String> f = parseFlatJson(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String id = f.get("id");
            String host = f.getOrDefault("host", "127.0.0.1");
            int port = parseInt(f.get("port"), 0);
            if (id == null || id.isBlank() || port <= 0) { send(ex, 400, "{\"code\":\"VALIDATION_ERROR\"}"); return; }
            boolean synced = "1".equals(ex.getRequestHeaders().getFirst("X-Registry-Sync"));
            if (synced) putLocal(id, host, port); else register(id, host, port);
            send(ex, 200, "{\"id\":\"" + esc(id) + "\",\"registered\":true}");
        } catch (RuntimeException e) {
            send(ex, 500, "{\"code\":\"INTERNAL_ERROR\"}");
        }
    }

    private void handleHeartbeat(HttpExchange ex) throws IOException {
        Map<String, String> f = parseFlatJson(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String id = f.get("id");
        Node n = id == null ? null : nodes.get(id);
        if (n == null) { send(ex, 404, "{\"code\":\"NOT_FOUND\"}"); return; }
        n.healthy = true;
        n.consecutiveFailures = 0;
        send(ex, 200, "{\"id\":\"" + esc(id) + "\",\"ok\":true}");
    }

    private void handleDeregister(HttpExchange ex) throws IOException {
        Map<String, String> f = parseFlatJson(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String id = f.get("id");
        if (id == null) { send(ex, 400, "{\"code\":\"VALIDATION_ERROR\"}"); return; }
        boolean synced = "1".equals(ex.getRequestHeaders().getFirst("X-Registry-Sync"));
        if (synced) removeLocal(id); else deregister(id);
        send(ex, 200, "{\"id\":\"" + esc(id) + "\",\"deregistered\":true}");
    }

    private void handleNodes(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder("[");
        List<Node> healthy = healthyNodes();
        for (int i = 0; i < healthy.size(); i++) {
            Node n = healthy.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(esc(n.id)).append("\",\"host\":\"").append(esc(n.host))
                    .append("\",\"port\":").append(n.port).append('}');
        }
        sb.append(']');
        send(ex, 200, sb.toString());
    }

    /** 后台健康检查：逐个 GET /health；连续失败达到阈值 → DOWN；成功一次 → 回 UP。 */
    public void probeAll() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();
        for (Node n : nodes.values()) {
            n.lastProbeAtMs = System.currentTimeMillis();
            boolean wasHealthy = n.healthy;
            boolean ok;
            try {
                HttpResponse<String> r = client.send(
                        HttpRequest.newBuilder(URI.create(n.baseUrl() + "/health"))
                                .timeout(Duration.ofMillis(800)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                ok = r.statusCode() == 200 && r.body().contains("\"status\":\"UP\"");
            } catch (Exception e) {
                ok = false;
            }
            if (ok) {
                n.consecutiveFailures = 0;
                n.healthy = true;
            } else {
                n.consecutiveFailures++;
                if (n.consecutiveFailures >= failureThreshold) n.healthy = false;
            }
            if (wasHealthy != n.healthy) publishChange("HEALTH", n.id);
        }
    }

    /** SSE 订阅：先推当前快照，再推每次变更；客户端无需轮询 /registry/nodes。 */
    private void handleWatch(HttpExchange ex) throws IOException {
        java.util.concurrent.BlockingQueue<String> q = new java.util.concurrent.LinkedBlockingQueue<>();
        watchers.add(q);
        try {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            ex.sendResponseHeaders(200, 0); // chunked
            java.io.OutputStream out = ex.getResponseBody();
            sendEvent(out, "{\"type\":\"SNAPSHOT\",\"nodes\":[" + nodesJson() + "]}");
            long deadline = System.currentTimeMillis() + 30_000;
            while (!closed && System.currentTimeMillis() < deadline) {
                String event = q.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (event != null) sendEvent(out, event);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // 客户端断开：静默结束
        } finally {
            watchers.remove(q);
            try { ex.close(); } catch (RuntimeException ignored) {}
        }
    }

    private static void sendEvent(java.io.OutputStream out, String json) throws IOException {
        out.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** close 标志：让 /registry/watch 的阻塞队列等待提前返回，避免 server.stop 卡到 watch 超时。 */
    private volatile boolean closed;

    @Override
    public void close() {
        closed = true;
        healthChecker.shutdownNow();
        for (java.util.concurrent.BlockingQueue<String> q : watchers) q.offer(""); // 唤醒 poll
        server.stop(0);
        workers.shutdownNow();
        try { workers.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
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

    private static int parseInt(String v, int fallback) {
        if (v == null) return fallback;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return fallback; }
    }

    private static String esc(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }

    /** 离线自检入口（门禁默认）：不启动网络，验证节点模型与健康判定约定。 */
    public static void main(String[] args) {
        Node n = new Node("n1", "127.0.0.1", 18091);
        if (!n.baseUrl().equals("http://127.0.0.1:18091")) throw new AssertionError("baseUrl 拼接错误");
        if (!n.healthy) throw new AssertionError("新注册节点应默认健康");
        if (!"n1".equals(n.id)) throw new AssertionError("节点 id 应保留");
        System.out.println("SKIP seckill.ServiceRegistry: 需启动注册中心才有网络交互");
        System.out.println("PASS seckill.ServiceRegistry: offline node model check only");
    }
}
