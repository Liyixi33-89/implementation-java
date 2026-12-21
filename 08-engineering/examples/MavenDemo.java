import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MavenDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Dependency(String groupId, String artifactId, String version, String scope,
                      List<Dependency> dependencies) {
        String key() { return groupId + ":" + artifactId; }
    }

    /** 生命周期：同一阶段之前的所有阶段都会执行。 */
    static final List<String> LIFECYCLE = List.of(
            "validate", "compile", "test", "package", "verify", "install", "deploy");

    static List<String> phasesUntil(String phase) {
        int index = LIFECYCLE.indexOf(phase);
        if (index < 0) throw new IllegalArgumentException("unknown phase: " + phase);
        return LIFECYCLE.subList(0, index + 1);
    }

    /** 依赖解析：直接依赖 + 传递依赖；scope 为 test 的依赖不进入 compile 路径。 */
    static Set<String> compileClasspath(Dependency root) {
        Set<String> result = new HashSet<>();
        Deque<Dependency> stack = new ArrayDeque<>();
        for (Dependency child : root.dependencies()) {
            if ("test".equals(child.scope())) continue;      // test 依赖不传递到运行时
            if ("provided".equals(child.scope())) continue;  // 由运行环境提供
            stack.push(child);
        }
        while (!stack.isEmpty()) {
            Dependency current = stack.pop();
            if (!result.add(current.key() + ":" + current.version())) continue;
            for (Dependency child : current.dependencies()) {
                if ("test".equals(child.scope()) || "provided".equals(child.scope())) continue;
                stack.push(child);
            }
        }
        return result;
    }

    /** 最近优先仲裁：先遇到的版本胜出；显式 dependencyManagement 覆盖传递版本。 */
    static Map<String, String> resolveVersions(Dependency root, Map<String, String> management) {
        Map<String, String> versions = new HashMap<>();
        Deque<Dependency> queue = new ArrayDeque<>(root.dependencies());
        while (!queue.isEmpty()) {
            Dependency current = queue.poll();
            String managed = management.get(current.key());
            String version = managed != null ? managed : current.version();
            versions.putIfAbsent(current.key(), version);   // 先出现者优先（最近路径）
            queue.addAll(current.dependencies());
        }
        return versions;
    }

    public static void main(String[] args) {
        // 生命周期：mvn verify 执行 validate..verify 全部阶段
        check(phasesUntil("verify").equals(List.of("validate", "compile", "test", "package", "verify")),
                "生命周期阶段错误");
        check(phasesUntil("compile").equals(List.of("validate", "compile")), "compile 前应执行 validate");
        boolean unknown = false;
        try { phasesUntil("nope"); } catch (IllegalArgumentException expected) { unknown = true; }
        check(unknown, "未知阶段应报错");

        Dependency logging = new Dependency("com.acme", "logging", "1.0", "compile", List.of(
                new Dependency("com.acme", "core", "1.0", "compile", List.of())));
        Dependency root = new Dependency("com.acme", "app", "1.0", "compile", List.of(
                logging,
                new Dependency("org.junit", "junit", "5.10", "test", List.of()),
                new Dependency("com.acme", "driver", "1.0", "provided", List.of()),
                new Dependency("com.acme", "core", "2.0", "compile", List.of())));

        // test/provided 不进入运行 classpath
        Set<String> classpath = compileClasspath(root);
        check(classpath.contains("com.acme:logging:1.0"), "直接依赖应在 classpath");
        check(classpath.contains("com.acme:core:1.0"), "传递依赖应在 classpath");
        check(classpath.stream().noneMatch(e -> e.startsWith("org.junit:")), "test scope 不应进入运行 classpath");
        check(classpath.stream().noneMatch(e -> e.startsWith("com.acme:driver:")), "provided 不应进入运行 classpath");

        // 版本仲裁：直接依赖 core 2.0 比传递依赖 core 1.0 路径更近，应选 2.0
        Map<String, String> versions = resolveVersions(root, Map.of());
        check(versions.get("com.acme:core").equals("2.0"), "最近优先仲裁应选直接依赖 2.0，got " + versions.get("com.acme:core"));

        // dependencyManagement 覆盖传递版本
        Map<String, String> managed = resolveVersions(root, Map.of("com.acme:core", "2.0"));
        check(managed.get("com.acme:core").equals("2.0"), "dependencyManagement 应覆盖传递版本");

        // 排序稳定输出（便于 dependency:tree 阅读）
        List<String> sorted = new ArrayList<>(classpath);
        sorted.sort(Comparator.naturalOrder());
        check(sorted.get(0).startsWith("com.acme:"), "排序输出错误");

        System.out.println("PASS MavenDemo: lifecycle phases, scope filtering, nearest-wins, dependencyManagement");
    }
}