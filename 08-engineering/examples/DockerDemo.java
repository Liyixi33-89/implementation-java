import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DockerDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Layer(String instruction, String hash, long sizeKb) {}

    /** 镜像：由若干层组成，层不可变，可被多个镜像共享。 */
    static final class Image {
        final String name;
        final List<Layer> layers = new ArrayList<>();
        Image(String name) { this.name = name; }
        long totalSizeKb() { return layers.stream().mapToLong(Layer::sizeKb).sum(); }
        boolean isValid() { return !layers.isEmpty(); }
    }

    /** Dockerfile 解析：每条指令生成一层，COPY/ADD 层在指令变化时才变化（缓存命中/失效）。 */
    static final class Dockerfile {
        final List<String> instructions = new ArrayList<>();
        final List<String> copySources = new ArrayList<>();

        Dockerfile from(String base) { instructions.add("FROM " + base); return this; }
        Dockerfile run(String command) { instructions.add("RUN " + command); return this; }
        Dockerfile copy(String source, String target) {
            instructions.add("COPY " + source + " " + target);
            copySources.add(source);
            return this;
        }
        Dockerfile expose(int port) { instructions.add("EXPOSE " + port); return this; }
        Dockerfile cmd(String command) { instructions.add("CMD " + command); return this; }

        /** 构建镜像：缓存命中的层复用（相同指令 + 相同源文件内容），未命中的层需重新执行。 */
        Image build(boolean sourceChanged, Map<String, Layer> buildCache) {
            Image image = new Image("app");
            boolean invalidated = false;
            for (String instruction : instructions) {
                boolean isCopy = instruction.startsWith("COPY ");
                boolean hit = !invalidated && buildCache.containsKey(instruction)
                        && !(isCopy && sourceChanged);
                if (isCopy && sourceChanged) invalidated = true;
                if (hit) {
                    image.layers.add(buildCache.get(instruction));
                    continue;
                }
                long size = instruction.startsWith("RUN ") ? 200 : 1;
                Layer layer = new Layer(instruction, Integer.toHexString(instruction.hashCode()), size);
                image.layers.add(layer);
                if (!invalidated) buildCache.put(instruction, layer);
                else invalidated = true;
            }
            return image;
        }
    }

    /** 多阶段构建：构建阶段（含编译工具）与运行阶段（只含 JRE + jar），只有运行阶段进入最终镜像。 */
    static Image multiStage(String baseJdk, String baseJre, String appJar) {
        Image finalImage = new Image("app-final");
        finalImage.layers.add(new Layer("FROM " + baseJre, "jre", 70_000));
        finalImage.layers.add(new Layer("COPY " + appJar, "jar", 25_000));
        finalImage.layers.add(new Layer("ENTRYPOINT java -jar app.jar", "entry", 1));
        return finalImage;
    }

    /** 容器：镜像 + 可写层 + 状态。 */
    static final class Container {
        final String id;
        final Image image;
        final List<String> writableLayer = new ArrayList<>();
        String state = "CREATED";

        Container(String id, Image image) { this.id = id; this.image = image; }

        void start() {
            if (!image.isValid()) throw new IllegalStateException("invalid image");
            state = "RUNNING";
        }
        void stop() { state = "EXITED"; }
        void exec(String command) {
            if (!"RUNNING".equals(state)) throw new IllegalStateException("container not running: " + state);
            writableLayer.add(command);
        }
        void rm() {
            if ("RUNNING".equals(state)) throw new IllegalStateException("must stop before rm");
            state = "REMOVED";
        }
    }

    /** Compose：解析依赖顺序（服务 A depends_on 服务 B → 先启动 B）。 */
    static List<String> startOrder(Map<String, List<String>> dependsOn) {
        List<String> order = new ArrayList<>();
        List<String> visiting = new ArrayList<>();
        for (String service : dependsOn.keySet()) visit(service, dependsOn, order, visiting);
        return order;
    }

    static void visit(String service, Map<String, List<String>> dependsOn,
                      List<String> order, List<String> visiting) {
        if (order.contains(service)) return;
        if (visiting.contains(service)) throw new IllegalStateException("cycle: " + visiting + " -> " + service);
        visiting.add(service);
        for (String dependency : dependsOn.getOrDefault(service, List.of())) {
            visit(dependency, dependsOn, order, visiting);
        }
        visiting.remove(service);
        order.add(service);
    }

    /** 资源限制：容器内存限制 + JVM 堆 = 容器内存的 75%（MaxRAMPercentage）。 */
    static long heapFromContainer(long containerMemoryMb, int percentage) {
        if (percentage <= 0 || percentage > 100) throw new IllegalArgumentException("percentage 1..100");
        return containerMemoryMb * percentage / 100;
    }

    public static void main(String[] args) {
        // 1) 镜像分层与缓存：第二次构建命中缓存
        Map<String, Layer> cache = new LinkedHashMap<>();
        Dockerfile dockerfile = new Dockerfile()
                .from("eclipse-temurin:21-jre")
                .copy("app.jar", "/app/app.jar")
                .run("java -version")
                .expose(8080)
                .cmd("java -jar /app/app.jar");
        Image first = dockerfile.build(false, cache);
        Image second = dockerfile.build(false, cache);
        check(first.layers.size() == 5 && second.layers.size() == 5, "镜像层数错误");
        check(second.layers.get(1) == first.layers.get(1), "相同指令应命中缓存复用层");

        // 2) COPY 源变化：该层及其后所有层缓存失效
        Image rebuilt = dockerfile.build(true, cache);
        check(rebuilt.layers.get(1) != first.layers.get(1), "源变化后 COPY 层应重新构建");
        check(rebuilt.layers.get(2) != first.layers.get(2), "之后的层也应失效");

        // 3) 多阶段构建：最终镜像不含 JDK 层（更小）
        Image multi = multiStage("eclipse-temurin:21-jdk", "eclipse-temurin:21-jre", "app.jar");
        check(multi.totalSizeKb() < 100_000, "多阶段构建应只含运行阶段: " + multi.totalSizeKb());
        check(multi.layers.stream().noneMatch(l -> l.instruction().contains("jdk")), "最终镜像不含 JDK");

        // 4) 容器生命周期：CREATED → RUNNING → EXITED → REMOVED
        Container container = new Container("c1", multi);
        check("CREATED".equals(container.state), "初始应为 CREATED");
        boolean notRunning = false;
        try { container.exec("id"); } catch (IllegalStateException e) { notRunning = true; }
        check(notRunning, "未启动容器不能 exec");
        container.start();
        container.exec("java -jar app.jar");
        check("RUNNING".equals(container.state) && container.writableLayer.size() == 1, "运行态与可写层错误");
        container.stop();
        check("EXITED".equals(container.state), "停止后应为 EXITED");
        container.rm();
        check("REMOVED".equals(container.state), "删除后应为 REMOVED");

        // 5) Compose 启动顺序：依赖优先
        Map<String, List<String>> dependsOn = new LinkedHashMap<>();
        dependsOn.put("app", List.of("db", "mq"));
        dependsOn.put("db", List.of());
        dependsOn.put("mq", List.of());
        List<String> order = startOrder(dependsOn);
        check(order.indexOf("db") < order.indexOf("app") && order.indexOf("mq") < order.indexOf("app"),
                "应优先启动依赖: " + order);
        check(order.size() == 3, "启动顺序应包含所有服务");

        // 6) 循环依赖：报错
        Map<String, List<String>> cyclic = new LinkedHashMap<>();
        cyclic.put("a", List.of("b"));
        cyclic.put("b", List.of("a"));
        boolean cycle = false;
        try { startOrder(cyclic); } catch (IllegalStateException e) { cycle = true; }
        check(cycle, "循环依赖应报错");

        // 7) 容器内存与 JVM 堆
        check(heapFromContainer(512, 75) == 384, "容器 512MB 应给堆 384MB");
        boolean invalid = false;
        try { heapFromContainer(512, 150); } catch (IllegalArgumentException e) { invalid = true; }
        check(invalid, "百分比越界应拒绝");

        System.out.println("PASS DockerDemo: layer cache invalidation, multi-stage, container state, compose order, memory limit");
    }
}