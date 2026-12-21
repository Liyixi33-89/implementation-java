import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class NioDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws IOException {
        // 1) Files + Path：日常文件读写用 NIO.2 的 Files 最简洁
        Path dir = Files.createTempDirectory("nio-demo-");
        Path path = dir.resolve("data.txt");
        try {
            Files.writeString(path, "hello 世界", StandardCharsets.UTF_8);
            check(Files.readString(path, StandardCharsets.UTF_8).equals("hello 世界"), "Files 读写错误");

            // 2) ByteBuffer 状态：position / limit / capacity 与 flip
            ByteBuffer buffer = ByteBuffer.allocate(16);
            buffer.put("hello".getBytes(StandardCharsets.UTF_8));
            check(buffer.position() == 5 && buffer.limit() == 16, "写模式下 position/limit 错误");
            buffer.flip(); // 写模式 -> 读模式：position=0, limit=原 position
            check(buffer.position() == 0 && buffer.limit() == 5, "flip 后状态错误");
            byte[] read = new byte[buffer.remaining()];
            buffer.get(read);
            check(new String(read, StandardCharsets.UTF_8).equals("hello"), "Buffer 读取错误");
            buffer.clear(); // 读模式 -> 写模式：position=0, limit=capacity
            check(buffer.position() == 0 && buffer.limit() == 16, "clear 后状态错误");

            // 3) FileChannel 读取
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                ByteBuffer buf = ByteBuffer.allocate(64);
                int readBytes = channel.read(buf);
                buf.flip();
                byte[] arr = new byte[buf.remaining()];
                buf.get(arr);
                check(readBytes > 0 && new String(arr, StandardCharsets.UTF_8).equals("hello 世界"),
                        "FileChannel 读取错误");
            }

            // 4) 非阻塞不等于异步：Selector 多路复用（单线程监听多个通道）
            try (java.nio.channels.ServerSocketChannel server = java.nio.channels.ServerSocketChannel.open();
                 java.nio.channels.SocketChannel client = java.nio.channels.SocketChannel.open();
                 java.nio.channels.Selector selector = java.nio.channels.Selector.open()) {
                server.bind(new java.net.InetSocketAddress("127.0.0.1", 0));
                client.connect(server.getLocalAddress());
                try (java.nio.channels.SocketChannel accepted = server.accept()) {
                    server.configureBlocking(false);
                    client.configureBlocking(false);
                    // 注册 OP_READ：只有通道可读时才被 select 返回；非阻塞通道本身不会阻塞线程
                    accepted.configureBlocking(false);
                    accepted.register(selector, java.nio.channels.SelectionKey.OP_READ);
                    client.write(ByteBuffer.wrap("ping".getBytes(StandardCharsets.UTF_8)));
                    int ready = selector.select(2000); // 最多等 2s，避免无界等待
                    check(ready >= 1, "select 应有就绪事件");
                    java.util.Iterator<java.nio.channels.SelectionKey> keys = selector.selectedKeys().iterator();
                    boolean readOk = false;
                    while (keys.hasNext()) {
                        java.nio.channels.SelectionKey key = keys.next();
                        if (key.isReadable()) {
                            java.nio.channels.SocketChannel ch = (java.nio.channels.SocketChannel) key.channel();
                            ByteBuffer buf = ByteBuffer.allocate(16);
                            int n = ch.read(buf);
                            buf.flip();
                            byte[] arr = new byte[buf.remaining()];
                            buf.get(arr);
                            readOk = n == 4 && new String(arr, StandardCharsets.UTF_8).equals("ping");
                        }
                        keys.remove();
                    }
                    check(readOk, "Selector 读事件结果错误");
                }
            }

            // 5) MappedByteBuffer：大文件零拷贝映射（演示小文件）
            try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
                FileChannel channel = raf.getChannel();
                MappedByteBuffer mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
                byte[] bytes = new byte[mapped.remaining()];
                mapped.get(bytes);
                check(new String(bytes, StandardCharsets.UTF_8).equals("hello 世界"), "Mapped 读取错误");
            }
        } finally {
            // Windows 上 MappedByteBuffer 映射未释放前文件无法删除（GC 释放时机不确定）。
            // 这里不强制失败，记录残留路径并继续；生产代码应避免对映射文件做删除依赖。
            try {
                Files.deleteIfExists(path);
                Files.deleteIfExists(dir.resolve("big.bin"));
                Files.deleteIfExists(dir);
            } catch (IOException e) {
                System.err.println("NIO 演示临时文件未能删除（Windows 映射持有）: " + e.getMessage());
            }
        }

        System.out.println("PASS NioDemo: Files/Path, ByteBuffer states, FileChannel, selector, map");
    }
}