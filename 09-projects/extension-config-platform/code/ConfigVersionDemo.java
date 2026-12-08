public final class ConfigVersionDemo {
    static final class Config {
        long version;
        String value = "initial";
        synchronized boolean publish(long expected, String next) {
            if (next == null || next.isBlank()) throw new IllegalArgumentException("配置不可为空");
            if (version != expected) return false;
            value = next;
            version++;
            return true;
        }
    }
    public static void main(String[] args) {
        Config config = new Config();
        if (!config.publish(0, "updated")) throw new AssertionError("发布失败");
        if (config.publish(0, "stale")) throw new AssertionError("旧版本应被拒");
        if (!config.publish(1, "initial") || config.version != 2) throw new AssertionError("回滚应发布新版本");
        System.out.println("PASS ConfigVersionDemo: version conflict, rollback as new version");
    }
}
