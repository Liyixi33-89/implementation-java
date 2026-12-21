import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

public final class SpiDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public interface PaymentPlugin {
        String name();
        String pay(long cents);
    }

    public static final class AlipayPlugin implements PaymentPlugin {
        @Override public String name() { return "alipay"; }
        @Override public String pay(long cents) { return "alipay:" + cents; }
    }

    public static final class WechatPlugin implements PaymentPlugin {
        @Override public String name() { return "wechat"; }
        @Override public String pay(long cents) { return "wechat:" + cents; }
    }

    /** 写一个真实的 META-INF/services/<接口全限定名> 文件，返回可加载它的类加载器。 */
    static ClassLoader loaderWith(Path dir, String interfaceName, String... impls) throws IOException {
        Path services = dir.resolve("META-INF").resolve("services");
        Files.createDirectories(services);
        Files.write(services.resolve(interfaceName),
                String.join("\n", impls).getBytes(StandardCharsets.UTF_8));
        return new URLClassLoader(new URL[]{dir.toUri().toURL()}, SpiDemo.class.getClassLoader());
    }

    static List<String> loadNames(ClassLoader loader) {
        List<String> names = new ArrayList<>();
        for (PaymentPlugin plugin : ServiceLoader.load(PaymentPlugin.class, loader)) {
            names.add(plugin.name());
        }
        return names;
    }

    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("spi-demo-");
        Path good = root.resolve("good");
        Path bad = root.resolve("bad");
        Path empty = root.resolve("empty");
        try {
            // 1) 正常加载两个实现：等价于类路径下有 META-INF/services/... 文件
            ClassLoader loader = loaderWith(good, PaymentPlugin.class.getName(),
                    AlipayPlugin.class.getName(), WechatPlugin.class.getName());
            List<String> names = loadNames(loader);
            check(names.equals(List.of("alipay", "wechat")), "应加载两个插件，got " + names);

            // 2) 通过接口调用实现，无需知道具体类
            List<String> paid = new ArrayList<>();
            for (PaymentPlugin plugin : ServiceLoader.load(PaymentPlugin.class, loader)) {
                paid.add(plugin.pay(100));
            }
            check(paid.equals(List.of("alipay:100", "wechat:100")), "插件调用失败: " + paid);

            // 3) 配置文件缺失：ServiceLoader 不抛异常，只是加载到空；业务需显式校验
            Files.createDirectories(empty);
            URLClassLoader none = new URLClassLoader(new URL[]{empty.toUri().toURL()},
                    SpiDemo.class.getClassLoader());
            check(loadNames(none).isEmpty(), "缺失 providers 时应加载 0 个");
            none.close();

            // 4) 配置中类不存在：迭代时抛 ServiceConfigurationError（Error，不是 Exception）
            ClassLoader badLoader = loaderWith(bad, PaymentPlugin.class.getName(),
                    AlipayPlugin.class.getName(), "not.exists.Plugin");
            boolean configError = false;
            try {
                loadNames(badLoader);
            } catch (ServiceConfigurationError expected) {
                configError = true;
            }
            check(configError, "类不存在应抛 ServiceConfigurationError");
            ((URLClassLoader) badLoader).close();

            // 5) 坏插件：类能加载但调用抛异常，业务层需处理
            PaymentPlugin broken = new PaymentPlugin() {
                @Override public String name() { return "broken"; }
                @Override public String pay(long cents) { throw new IllegalStateException("broken"); }
            };
            boolean pluginFailed = false;
            try {
                broken.pay(1);
            } catch (IllegalStateException expected) {
                pluginFailed = true;
            }
            check(pluginFailed, "坏插件调用应抛异常");
        } finally {
            // 清理临时目录（Windows 下先关 URLClassLoader 再删除）
            deleteQuietly(root);
        }

        System.out.println("PASS SpiDemo: ServiceLoader providers, missing config, ServiceConfigurationError, cleanup");
    }

    private static void deleteQuietly(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Windows 文件占用时保留，不影响断言结果
                }
            }
        }
    }
}