import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CiCdDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Step(String name, boolean blocks) {}

    /** 流水线按顺序执行；任何 blocking 步骤失败则停止后续步骤（fail fast）。 */
    static final class Pipeline {
        final List<Step> steps = new ArrayList<>();
        final List<String> executed = new ArrayList<>();
        boolean failed;

        Pipeline add(String name, boolean blocks) { steps.add(new Step(name, blocks)); return this; }

        /** 每个步骤返回 true 表示成功。 */
        boolean run(java.util.function.Function<Step, Boolean> runner) {
            for (Step step : steps) {
                executed.add(step.name());
                boolean ok = Boolean.TRUE.equals(runner.apply(step));
                if (!ok && step.blocks()) {
                    failed = true;
                    return false;
                }
            }
            return !failed;
        }
    }

    /** 模拟变更影响范围：只改文档时不跑全量测试（条件执行）。 */
    static List<String> stepsForChanges(List<String> changedFiles) {
        List<String> steps = new ArrayList<>();
        boolean codeChanged = changedFiles.stream().anyMatch(f -> f.endsWith(".java") || f.endsWith(".py"));
        boolean docsOnly = !changedFiles.isEmpty() && changedFiles.stream().allMatch(f -> f.endsWith(".md"));
        steps.add("checkout");
        steps.add("setup-java");
        if (codeChanged) {
            steps.add("compile");
            steps.add("test");
        } else if (docsOnly) {
            steps.add("markdown-check");
        }
        steps.add("package");
        return steps;
    }

    /** 质量门禁：测试通过 + 结构检查通过 + 无越权改动才算通过。 */
    record GateResult(boolean testsPass, boolean lintPass, boolean protectedFilesUntouched) {
        boolean passed() { return testsPass && lintPass && protectedFilesUntouched; }
        List<String> failedReasons() {
            List<String> reasons = new ArrayList<>();
            if (!testsPass) reasons.add("tests failed");
            if (!lintPass) reasons.add("lint failed");
            if (!protectedFilesUntouched) reasons.add("protected files modified");
            return reasons;
        }
    }

    /** 分支保护：受保护分支必须经过 PR + 检查通过才能合并。 */
    static boolean canMerge(String targetBranch, boolean fromPullRequest, GateResult gates) {
        boolean protectedBranch = List.of("main", "release").contains(targetBranch);
        if (protectedBranch) return fromPullRequest && gates.passed();
        return true;
    }

    public static void main(String[] args) {
        // 1) 流水线：失败的 blocking 步骤会终止后续步骤（fail fast）
        Pipeline pipeline = new Pipeline()
                .add("checkout", true)
                .add("compile", true)
                .add("test", true)
                .add("package", true)
                .add("publish", false);
        boolean ok = pipeline.run(step -> !"test".equals(step.name()));
        check(!ok && pipeline.failed, "test 失败应终止流水线");
        check(pipeline.executed.equals(List.of("checkout", "compile", "test")),
                "失败后不应执行 package/publish: " + pipeline.executed);

        // 2) 非阻塞步骤失败不阻断（如可选的报告步骤）
        Pipeline optional = new Pipeline()
                .add("checkout", true)
                .add("report", false)
                .add("package", true);
        boolean optionalOk = optional.run(step -> !"report".equals(step.name()));
        check(optionalOk && optional.executed.contains("package"), "非阻塞步骤失败不应阻断后续");

        // 3) 条件执行：只改文档时不跑编译/测试
        List<String> docsSteps = stepsForChanges(List.of("README.md", "docs/a.md"));
        check(docsSteps.contains("markdown-check") && docsSteps.contains("package"), "文档改动步骤错误: " + docsSteps);
        check(!docsSteps.contains("test"), "文档改动不应跑测试");
        List<String> codeSteps = stepsForChanges(List.of("src/Main.java"));
        check(codeSteps.contains("compile") && codeSteps.contains("test"), "代码改动应跑编译与测试: " + codeSteps);
        check(!codeSteps.contains("markdown-check"), "代码改动不应只做文档检查");

        // 4) 质量门禁：三项全过才通过
        check(new GateResult(true, true, true).passed(), "全过应通过");
        GateResult testsFail = new GateResult(false, true, true);
        check(!testsFail.passed() && testsFail.failedReasons().equals(List.of("tests failed")),
                "测试失败原因错误: " + testsFail.failedReasons());
        GateResult multiFail = new GateResult(false, false, true);
        check(multiFail.failedReasons().size() == 2, "应报告两个失败原因");

        // 5) 分支保护：main 必须 PR + 门禁通过；feature 分支可直接推送
        check(!canMerge("main", false, new GateResult(true, true, true)), "main 不允许直接推送");
        check(!canMerge("main", true, new GateResult(false, true, true)), "main 门禁失败不允许合并");
        check(canMerge("main", true, new GateResult(true, true, true)), "main PR + 门禁通过可合并");
        check(canMerge("feature/x", false, new GateResult(false, false, false)), "feature 分支可自由推送");

        // 6) 受保护文件改动：门禁拒绝（如误改 release 流程配置）
        GateResult protectedTouched = new GateResult(true, true, false);
        check(!protectedTouched.passed() && protectedTouched.failedReasons().contains("protected files modified"),
                "应拒绝受保护文件改动");

        // 7) 流水线元数据：阶段与并行（矩阵构建）示意
        Map<String, List<String>> matrix = new LinkedHashMap<>();
        matrix.put("java", List.of("17", "21"));
        matrix.put("os", List.of("ubuntu-latest"));
        int jobs = matrix.get("java").size() * matrix.get("os").size();
        check(jobs == 2, "矩阵任务数错误");
        check(matrix.containsKey("java") && matrix.containsKey("os"), "矩阵维度");

        System.out.println("PASS CiCdDemo: fail-fast pipeline, conditional steps, gate, branch protection, matrix");
    }
}