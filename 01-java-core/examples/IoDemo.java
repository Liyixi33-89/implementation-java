import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class IoDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Row(String name, int quantity) {}

    /** 流式读取 UTF-8 CSV：逐行处理，不把整个文件读入内存。 */
    static List<Row> readCsv(Path file) throws IOException {
        List<Row> rows = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;               // 跳过空行
                String[] parts = line.split(",", -1);
                if (parts.length != 2) throw new IllegalArgumentException("列数不对: " + line);
                rows.add(new Row(parts[0], Integer.parseInt(parts[1].trim())));
            }
        }
        return rows;
    }

    static void writeCsv(Path file, List<Row> rows) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            for (Row row : rows) writer.write(row.name() + "," + row.quantity() + "\n");
        }
    }

    public static void main(String[] args) throws IOException {
        Path dir = Files.createTempDirectory("io-demo-");
        Path file = dir.resolve("orders.csv");
        try {
            // 写入含中文内容（UTF-8）
            writeCsv(file, List.of(new Row("苹果", 3), new Row("香蕉", 5)));
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            check(raw.contains("苹果") && raw.contains("香蕉"), "UTF-8 中文写入/读取错误");

            // 读取并跳过空行
            Files.writeString(file, "苹果,3\n\n香蕉,5\n", StandardCharsets.UTF_8);
            List<Row> rows = readCsv(file);
            check(rows.size() == 2, "空行应被跳过");
            check(rows.get(0).name().equals("苹果") && rows.get(0).quantity() == 3, "第一行解析错误");
            check(rows.get(1).quantity() == 5, "第二行解析错误");

            // 文件不存在：NoSuchFileException（IOException 子类）
            boolean missing = false;
            try {
                readCsv(dir.resolve("absent.csv"));
            } catch (NoSuchFileException expected) {
                missing = true;
            }
            check(missing, "文件不存在应抛 NoSuchFileException");

            // 列数不对：业务校验失败
            Path bad = dir.resolve("bad.csv");
            Files.writeString(bad, "只有一列\n", StandardCharsets.UTF_8);
            boolean malformed = false;
            try {
                readCsv(bad);
            } catch (IllegalArgumentException expected) {
                malformed = true;
            }
            check(malformed, "列数不对应被拒绝");

            // 行数统计（小文件快速演示，不代表大文件策略）
            check(Files.readAllLines(file, StandardCharsets.UTF_8).size() == 3, "行数统计错误");

            // 字节与字符编码差异：UTF-8 中文字符占 3 字节
            byte[] bytes = "苹果".getBytes(StandardCharsets.UTF_8);
            check(bytes.length == 6, "UTF-8 中文应为 3 字节/字，got " + bytes.length);
            check(new String(bytes, StandardCharsets.UTF_8).equals("苹果"), "解码错误");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir.resolve("bad.csv"));
            Files.deleteIfExists(dir);
        }

        System.out.println("PASS IoDemo: UTF-8 CSV stream, blank lines, missing file, malformed row, cleanup");
    }
}