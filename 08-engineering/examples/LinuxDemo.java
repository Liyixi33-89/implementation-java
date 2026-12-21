import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class LinuxDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟日志行：时间、级别、消息。 */
    record LogLine(String time, String level, String message) {}

    static List<LogLine> parseLogs(List<String> lines) {
        List<LogLine> result = new ArrayList<>();
        for (String line : lines) {
            if (line == null || line.isBlank()) continue;
            String[] parts = line.split("\\s+", 3);
            if (parts.length < 3) continue;
            result.add(new LogLine(parts[0], parts[1], parts[2]));
        }
        return result;
    }

    /** 统计错误码出现次数（等价 grep ERROR | sort | uniq -c）。 */
    static List<String> topErrors(List<LogLine> logs, int limit) {
        return logs.stream()
                .filter(l -> "ERROR".equals(l.level()))
                .collect(java.util.stream.Collectors.groupingBy(LogLine::message,
                        java.util.stream.Collectors.counting()))
                .entrySet().stream()
                .sorted(Comparator.<java.util.Map.Entry<String, Long>>comparingLong(e -> e.getValue())
                        .reversed()
                        .thenComparing(java.util.Map.Entry::getKey))
                .limit(limit)
                .map(e -> e.getValue() + " " + e.getKey())
                .toList();
    }

    /** 磁盘占用 Top N 目录（等价 du -sh | sort -h | tail）。 */
    record DirUsage(String path, long bytes) {}

    static List<DirUsage> smallestFirst(List<DirUsage> usages) {
        return usages.stream().sorted(Comparator.comparingLong(DirUsage::bytes)).toList();
    }

    public static void main(String[] args) throws IOException {
        // 1) 日志解析与 Top 错误
        List<LogLine> logs = parseLogs(List.of(
                "10:00:01 ERROR DB_TIMEOUT",
                "10:00:02 INFO started",
                "10:00:03 ERROR DB_TIMEOUT",
                "10:00:04 ERROR AUTH_FAILED",
                "",
                "10:00:05 ERROR DB_TIMEOUT"));
        check(logs.size() == 5, "空白行应被跳过");
        check(topErrors(logs, 2).equals(List.of("3 DB_TIMEOUT", "1 AUTH_FAILED")),
                "错误统计错误: " + topErrors(logs, 2));

        // 2) 进程/端口：本地绑定一个临时端口，验证端口被占用后可被识别
        ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        try {
            int port = socket.getLocalPort();
            check(port > 0, "本地端口应可绑定");
            // 模拟 ss -lntp：检查该端口是否已被监听（这里通过尝试再次绑定失败来判断）
            boolean inUse = false;
            try (ServerSocket second = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
                inUse = false;
            } catch (IOException expected) {
                inUse = true;
            }
            check(inUse, "已监听端口应被识别为占用");
        } finally {
            socket.close();
        }

        // 3) 文件与权限：临时目录读写、权限检查（POSIX 才检查，Windows 跳过）
        Path dir = Files.createTempDirectory("linux-demo-");
        try {
            Path log = dir.resolve("app.log");
            Files.writeString(log, "line1\nline2\n", StandardCharsets.UTF_8);
            check(Files.size(log) > 0, "日志写入失败");
            check(Files.isReadable(log), "临时文件应可读");

            Path sub = dir.resolve("a/b/c");
            Files.createDirectories(sub);
            Files.writeString(sub.resolve("x.txt"), "x", StandardCharsets.UTF_8);
            // 模拟 du -sh：递归统计子目录大小
            long total = 0;
            try (var stream = Files.walk(dir)) {
                for (Path p : stream.filter(Files::isRegularFile).toList()) total += Files.size(p);
            }
            check(total >= 2, "目录统计错误");
        } finally {
            try (var stream = Files.walk(dir)) {
                stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) { }
                });
            }
        }

        // 4) 文本过滤：grep 逻辑（包含关键字的行）
        List<String> allLines = List.of("started", "DB_TIMEOUT error", "started", "AUTH_FAILED");
        long started = allLines.stream().filter(l -> l.contains("started")).count();
        check(started == 2, "grep 计数错误");
        check(smallestFirst(List.of(new DirUsage("/var", 1000), new DirUsage("/tmp", 20),
                new DirUsage("/home", 500))).get(0).path().equals("/tmp"), "占用排序错误");

        // 5) 诊断原则：只读命令优先（top/ps/free/df/du/ss/netstat/jstack），
        //    在隔离环境演练；不要在生产直接 kill -9 或删除数据
        System.out.println("PASS LinuxDemo: log top errors, port bind check, du walk, grep count, cleanup");
    }
}