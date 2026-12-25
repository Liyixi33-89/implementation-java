package seckill;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 注册中心 SSE 订阅客户端（网关侧本地缓存 + 断线自动重连）：
 * - 订阅 GET /registry/watch，收到 SNAPSHOT / REGISTER / DEREGISTER / HEALTH 事件后整体替换本地健康节点缓存；
 * - 连接断开或服务端关闭流 → 自动重连（退避 100ms 起、上限 2s），记录重连次数；
 * - 网关读 healthyNodes() 用缓存（不必每次请求都查注册中心）；缓存未初始化时为空列表，网关回退读注册中心。
 */
public final class RegistryWatcher implements AutoCloseable {
    private final String registryBase;
    private volatile List<ServiceRegistry.Node> cached = List.of();
    private final AtomicInteger reconnects = new AtomicInteger();
    private final AtomicInteger events = new AtomicInteger();
    private volatile boolean running;
    private volatile HttpURLConnection current;
    private volatile java.io.InputStream currentIn;
    private Thread thread;

    public RegistryWatcher(String registryBase) {
        this.registryBase = registryBase;
    }

    public void start() {
        running = true;
        thread = new Thread(this::loop, "registry-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    public List<ServiceRegistry.Node> healthyNodes() { return cached; }
    public int reconnectCount() { return reconnects.get(); }
    public int eventCount() { return events.get(); }
    public boolean hasSnapshot() { return !cached.isEmpty() || events.get() > 0; }

    private void loop() {
        long backoff = 100;
        while (running) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(registryBase + "/registry/watch").openConnection();
                conn.setConnectTimeout(1000);
                conn.setReadTimeout(500); // 短读超时：靠 SocketTimeoutException 周期性检查 running
                current = conn;
                java.io.InputStream rawIn = conn.getInputStream();
                currentIn = rawIn;
                StringBuilder buf = new StringBuilder();
                byte[] chunk = new byte[512];
                while (running) {
                    int n;
                    try {
                        n = rawIn.read(chunk);
                    } catch (java.net.SocketTimeoutException te) {
                        continue; // 正常：无数据，回去检查 running
                    }
                    if (n < 0) break; // 服务端关闭
                    buf.append(new String(chunk, 0, n, StandardCharsets.UTF_8));
                    int nl;
                    while ((nl = buf.indexOf("\n")) >= 0) {
                        String line = buf.substring(0, nl).trim();
                        buf.delete(0, nl + 1);
                        if (line.startsWith("data: ")) {
                            apply(line.substring(6));
                            backoff = 100;
                        }
                    }
                }
            } catch (IOException ignored) {
                // 断线：走下面的重连
            } finally {
                current = null;
                currentIn = null;
            }
            if (!running) break;
            reconnects.incrementAndGet();
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
            backoff = Math.min(2000, backoff * 2);
        }
    }

    /** 解析事件 JSON 的 nodes 数组并替换缓存。 */
    private void apply(String eventJson) {
        int key = eventJson.indexOf("\"nodes\":[");
        if (key < 0) return;
        String arr = eventJson.substring(key + 9);
        int end = arr.indexOf(']');
        if (end >= 0) arr = arr.substring(0, end);
        List<ServiceRegistry.Node> next = new ArrayList<>();
        int i = 0;
        while ((i = arr.indexOf("\"id\":\"", i)) >= 0) {
            int s = i + 6; // "id":" 为 6 个字符
            int e = arr.indexOf('"', s);
            if (e < 0) break;
            String id = arr.substring(s, e);
            int hk = arr.indexOf("\"host\":\"", e);
            if (hk < 0) break;
            int hs = hk + 8;
            int he = arr.indexOf('"', hs);
            if (he < 0) break;
            String host = arr.substring(hs, he);
            int pk = arr.indexOf("\"port\":", he);
            if (pk < 0) break;
            int ps = pk + 7;
            int pe = ps;
            while (pe < arr.length() && (Character.isDigit(arr.charAt(pe)))) pe++;
            next.add(new ServiceRegistry.Node(id, host, Integer.parseInt(arr.substring(ps, pe))));
            i = pe;
        }
        cached = List.copyOf(next);
        events.incrementAndGet();
    }

    @Override
    public void close() {
        running = false;
        // 不关流也不调 disconnect：chunked 流的 close() 会阻塞到服务端结束响应。
        // 读循环设了 500ms 读超时，running=false 后最多 500ms 自行退出。
        if (thread != null) {
            thread.interrupt();
            try { thread.join(3000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
    }

    /** 离线自检入口（门禁默认）：不联网，仅校验事件 JSON 解析。 */
    public static void main(String[] args) {
        RegistryWatcher w = new RegistryWatcher("http://127.0.0.1:1");
        w.apply("{\"type\":\"SNAPSHOT\",\"nodes\":[{\"id\":\"A\",\"host\":\"127.0.0.1\",\"port\":18091},"
                + "{\"id\":\"B\",\"host\":\"127.0.0.1\",\"port\":18092}]}");
        List<ServiceRegistry.Node> nodes = w.healthyNodes();
        if (nodes.size() != 2 || !nodes.get(0).id.equals("A") || nodes.get(1).port != 18092) {
            throw new AssertionError("事件解析错误: " + nodes);
        }
        w.apply("{\"type\":\"HEALTH\",\"id\":\"A\",\"nodes\":[{\"id\":\"B\",\"host\":\"127.0.0.1\",\"port\":18092}]}");
        if (w.healthyNodes().size() != 1) throw new AssertionError("缓存应被整体替换为 1 个节点");
        System.out.println("SKIP seckill.RegistryWatcher: 需真实注册中心才有订阅");
        System.out.println("PASS seckill.RegistryWatcher: offline event-parse check only");
    }
}
