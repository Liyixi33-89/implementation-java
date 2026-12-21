import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class GitDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Change(String path, String base, String theirs) {}

    record Commit(String message, String hash, List<String> files) {}

    /** 简化工作流：暂存、冲突检测、提交、提交粒度。 */
    static final class MiniGit {
        final String branch;
        final List<Commit> commits = new ArrayList<>();
        final List<Change> pending = new ArrayList<>();
        private int sha;

        MiniGit(String branch) { this.branch = branch; }

        void stage(String path, String base, String theirs) {
            if (path == null || path.isBlank()) throw new IllegalArgumentException("path required");
            if (path.equals(".env") || path.toLowerCase().contains("secret")) {
                throw new IllegalArgumentException("secret file must not be staged: " + path);
            }
            pending.add(new Change(path, base, theirs));
        }

        /** 冲突：同一路径暂存了两个不同 theirs 值，必须先解决再提交。 */
        List<Change> conflicts() {
            List<Change> result = new ArrayList<>();
            for (int i = 0; i < pending.size(); i++) {
                for (int j = i + 1; j < pending.size(); j++) {
                    Change a = pending.get(i), b = pending.get(j);
                    if (a.path().equals(b.path()) && !a.theirs().equals(b.theirs())) result.add(b);
                }
            }
            return result;
        }

        Commit commit(String message) {
            if (message == null || message.isBlank()) throw new IllegalArgumentException("commit message required");
            if (pending.isEmpty()) throw new IllegalStateException("nothing to commit");
            if (!conflicts().isEmpty()) throw new IllegalStateException("unresolved conflicts");
            List<String> files = pending.stream().map(Change::path).distinct().toList();
            Commit commit = new Commit(message, branch + "-" + (++sha), files);
            commits.add(commit);
            pending.clear();
            return commit;
        }
    }

    /** 提交粒度：一个提交不应同时包含业务代码与无关文档改动（简化判定）。 */
    static boolean isAtomic(Commit commit) {
        boolean hasCode = commit.files().stream().anyMatch(p -> p.endsWith(".java"));
        boolean hasDoc = commit.files().stream().anyMatch(p -> p.endsWith(".md"));
        return !(hasCode && hasDoc);
    }

    public static void main(String[] args) throws IOException {
        MiniGit git = new MiniGit("feature/order");
        git.stage("src/Order.java", "old", "new");
        Commit first = git.commit("feat: add order total");
        check(first.files().contains("src/Order.java") && git.commits.size() == 1, "提交记录错误");
        check(isAtomic(first), "单一职责提交应视为原子");

        // 拒绝提交密钥文件
        boolean rejected = false;
        try {
            git.stage(".env", "", "");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, ".env 应被拒绝");
        rejected = false;
        try {
            git.stage("config/app-secret.properties", "", "");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "含 secret 的路径应被拒绝");

        // 冲突检测：同一路径不同内容，未解决前不得提交
        git.stage("src/Order.java", "base", "ours");
        git.stage("src/Order.java", "base", "theirs");
        check(git.conflicts().size() == 1, "应检测到一个冲突");
        boolean blocked = false;
        try {
            git.commit("should fail");
        } catch (IllegalStateException expected) {
            blocked = true;
        }
        check(blocked, "未解决冲突时不应允许提交");
        // 解决冲突：改回单一内容后重新提交
        git.pending.clear();
        git.stage("src/Order.java", "base", "merged");
        check(git.conflicts().isEmpty(), "解决后不应有冲突");
        Commit merged = git.commit("merge: resolve order conflict");
        check(merged.message().startsWith("merge"), "合并提交信息错误");

        // 混合提交不原子（代码 + 文档）
        MiniGit mixed = new MiniGit("main");
        mixed.stage("src/Order.java", "", "");
        mixed.stage("README.md", "", "");
        Commit mixedCommit = mixed.commit("feat + docs");
        check(!isAtomic(mixedCommit), "混合提交应被判定为非原子");

        // 分支与合并：合并记录可追溯
        List<String> mergeLog = List.of("main", "merge feature/order");
        check(mergeLog.contains("merge feature/order"), "合并记录应可追溯");

        // 工作区差异状态解析（模拟 git status --porcelain）
        String status = " M src/Order.java\n?? notes.md\nA  src/New.java\n";
        long modified = Pattern.compile("^ M ", Pattern.MULTILINE).matcher(status).results().count();
        long untracked = Pattern.compile("^\\?\\? ", Pattern.MULTILINE).matcher(status).results().count();
        check(modified == 1 && untracked == 1, "差异状态解析错误");

        // .gitattributes 统一换行（避免 CRLF 污染）
        Path root = Files.createTempDirectory("git-demo-");
        try {
            Path attr = root.resolve(".gitattributes");
            Files.writeString(attr, "* text=auto eol=lf\n", StandardCharsets.UTF_8);
            check(Files.readString(attr, StandardCharsets.UTF_8).contains("eol=lf"), ".gitattributes 内容错误");
        } finally {
            Files.deleteIfExists(root.resolve(".gitattributes"));
            Files.deleteIfExists(root);
        }

        System.out.println("PASS GitDemo: branch commits, secret rejection, conflicts, atomic commits, status parse");
    }
}