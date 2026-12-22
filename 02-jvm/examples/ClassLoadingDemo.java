import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ClassLoadingDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 演示：同一个类被不同类加载器加载 → 两个不同的 Class 对象（类型隔离）。 */
    static final class ParentFirstLoader extends ClassLoader {
        final byte[] bytes;
        final String target;

        ParentFirstLoader(ClassLoader parent, String target, byte[] bytes) {
            super(parent);
            this.target = target;
            this.bytes = bytes;
        }

        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (target.equals(name)) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) loaded = defineClass(name, bytes, 0, bytes.length);
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }
    }

    /** 破坏双亲委派：先自己加载，找不到再委托父加载器（常用于隔离/热部署场景）。 */
    static final class ChildFirstLoader extends ClassLoader {
        final byte[] bytes;
        final String target;

        ChildFirstLoader(ClassLoader parent, String target, byte[] bytes) {
            super(parent);
            this.target = target;
            this.bytes = bytes;
        }

        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (target.equals(name)) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) loaded = defineClass(name, bytes, 0, bytes.length);
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }
    }

    /** 双亲委派：先父后子；父加载器能加载的类不会走到子加载器。 */
    static final class ParentDelegationDemo {
        final StringBuilder trace = new StringBuilder();

        Class<?> load(ClassLoader parent, ClassLoader child, String name) throws ClassNotFoundException {
            try {
                Class<?> c = parent.loadClass(name);
                trace.append("parent-loaded:").append(name);
                return c;
            } catch (ClassNotFoundException notInParent) {
                Class<?> c = child.loadClass(name);
                trace.append("child-loaded:").append(name);
                return c;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        // 1) 类加载的基本入口：当前类由 AppClassLoader 加载
        ClassLoader loader = ClassLoadingDemo.class.getClassLoader();
        check(loader != null && loader.getParent() != null, "应有类加载器层级");
        String appName = ClassLoader.getSystemClassLoader().getClass().getName();
        check(appName.contains("AppClassLoader"), "系统类加载器应为 AppClassLoader: " + appName);

        // 2) 父加载器能加载的类：双亲委派优先父加载器
        Class<?> stringClass = ClassLoader.getSystemClassLoader().loadClass("java.lang.String");
        check(stringClass == String.class, "String 应由平台/引导加载器加载，类型一致");

        // 3) 同一类被两个不同 ClassLoader 加载 → 两个 Class，不相等
        Path dir = Files.createTempDirectory("class-loading-");
        try {
            // 编译一个极简的类：package demo; public class Sample { public static String value(){return "v1";} }
            Path src = dir.resolve("Sample.java");
            Files.writeString(src,
                    "package demo;\npublic class Sample { public static String value() { return \"v1\"; } }\n",
                    StandardCharsets.UTF_8);
            Process compile = new ProcessBuilder("javac", "-d", dir.toString(), src.toString())
                    .redirectErrorStream(true).start();
            check(compile.waitFor() == 0, "编译临时类失败");
            Path classFile = dir.resolve("demo/Sample.class");
            byte[] bytes = Files.readAllBytes(classFile);

            ClassLoader parent = ClassLoadingDemo.class.getClassLoader();
            ChildFirstLoader loaderA = new ChildFirstLoader(parent, "demo.Sample", bytes);
            ChildFirstLoader loaderB = new ChildFirstLoader(parent, "demo.Sample", bytes);
            Class<?> classA = loaderA.loadClass("demo.Sample");
            Class<?> classB = loaderB.loadClass("demo.Sample");
            check(classA != classB, "不同类加载器加载的同类应不相等");
            check(classA.getName().equals(classB.getName()), "类名相同");
            check(classA.getMethod("value").invoke(null).equals("v1"), "反射调用静态方法失败");

            // 同一个 loader 再次加载：返回同一个 Class（缓存）
            check(loaderA.loadClass("demo.Sample") == classA, "同一加载器应复用已加载类");

            // 4) 双亲委派：父加载器已有类加载权 → 用 URLClassLoader 演示隔离
            try (URLClassLoader urlLoader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, parent)) {
                Class<?> loaded = urlLoader.loadClass("demo.Sample");
                check(loaded != null && loaded.getMethod("value").invoke(null).equals("v1"), "URLClassLoader 加载失败");
                // URLClassLoader 也会先委托父加载器；parent 里没有 demo.Sample，所以由自己加载
                check(loaded.getClassLoader() == urlLoader, "应由 URLClassLoader 加载");
            }

            // 5) 加载不存在的类：ClassNotFoundException
            boolean notFound = false;
            try { loaderA.loadClass("demo.Missing"); }
            catch (ClassNotFoundException expected) { notFound = true; }
            check(notFound, "不存在的类应抛 ClassNotFoundException");
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) { }
                });
            }
        }

        // 6) ClassLoader 的层级：bootstrap（null）× Ext/Platform × App
        ClassLoader system = ClassLoader.getSystemClassLoader();
        check(system.getParent() != null, "App 的父加载器（平台加载器）非空");
        check(system.getParent().getParent() == null, "平台加载器的父为 bootstrap（null）");

        // 7) 线程上下文类加载器：默认继承父线程
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        check(context != null, "线程上下文类加载器非空");

        System.out.println("PASS ClassLoadingDemo: delegation, loader identity, isolation, ClassNotFoundException");
    }
}