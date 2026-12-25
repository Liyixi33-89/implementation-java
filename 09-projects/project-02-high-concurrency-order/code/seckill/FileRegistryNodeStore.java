package seckill;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 注册中心节点存储的本地快照文件实现（默认，零依赖）。 */
public final class FileRegistryNodeStore implements RegistryNodeStore {
    private final Path file;

    public FileRegistryNodeStore(Path file) {
        this.file = file;
    }

    @Override
    public void save(List<Entry> nodes) {
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            StringBuilder sb = new StringBuilder();
            for (Entry n : nodes) {
                sb.append(n.id()).append('\t').append(n.host()).append('\t').append(n.port()).append('\n');
            }
            Files.writeString(file, sb.toString());
        } catch (IOException ignored) {
            // 快照写失败不影响内存服务发现
        }
    }

    @Override
    public List<Entry> load() {
        List<Entry> list = new ArrayList<>();
        if (!Files.exists(file)) return list;
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank()) continue;
                String[] p = line.split("\t");
                if (p.length == 3) list.add(new Entry(p[0], p[1], Integer.parseInt(p[2])));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static void main(String[] args) throws IOException {
        java.nio.file.Path dir = Files.createTempDirectory("file-registry-store-");
        try {
            java.nio.file.Path f = dir.resolve("nodes.snapshot");
            FileRegistryNodeStore store = new FileRegistryNodeStore(f);
            store.save(List.of(new Entry("A", "127.0.0.1", 18091), new Entry("B", "127.0.0.1", 18092)));
            List<Entry> loaded = store.load();
            if (loaded.size() != 2 || !loaded.get(0).id().equals("A") || loaded.get(1).port() != 18092) {
                throw new AssertionError("文件快照读写错误: " + loaded);
            }
            System.out.println("PASS seckill.FileRegistryNodeStore: snapshot save/load roundtrip");
        } finally {
            Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
