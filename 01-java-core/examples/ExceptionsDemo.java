import java.io.IOException;

public final class ExceptionsDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static class DomainException extends RuntimeException {
        final String code;
        DomainException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    static final class Resource implements AutoCloseable {
        final String name;
        final boolean failOnClose;
        boolean closed;
        Resource(String name, boolean failOnClose) {
            this.name = name;
            this.failOnClose = failOnClose;
        }
        @Override public void close() throws Exception {
            closed = true;
            if (failOnClose) throw new Exception("close failed: " + name);
        }
    }

    static void openAndFail() throws Exception {
        Resource first = new Resource("first", true);
        try (first; Resource second = new Resource("second", false)) {
            throw new IOException("body failed");
        }
    }

    /** 包装时不丢 cause：上层能看到根因。 */
    static DomainException wrap(IOException e) {
        return new DomainException("IO_FAILED", "读取配置失败", e);
    }

    public static void main(String[] args) {
        IOException root = new IOException("disk full");
        DomainException wrapped = wrap(root);
        check(wrapped.getCause() == root, "包装应保留原始 cause");
        check("IO_FAILED".equals(wrapped.code), "错误码错误");
        check("读取配置失败".equals(wrapped.getMessage()), "顶层消息应面向用户");

        // try-with-resources：关闭顺序为逆序，body 异常为主，close 异常进 suppressed
        Throwable thrown = null;
        Resource[] refs = new Resource[2];
        try {
            Resource a = new Resource("a", false);
            Resource b = new Resource("b", true);
            refs[0] = a;
            refs[1] = b;
            try (a; b) {
                throw new IOException("body");
            }
        } catch (Exception e) {
            thrown = e;
        }
        check(thrown instanceof IOException && "body".equals(thrown.getMessage()), "主异常应为 body");
        check(refs[1].closed && refs[0].closed, "两个资源都应关闭");
        check(thrown.getSuppressed().length == 1, "close 异常应进入 suppressed");
        check("close failed: b".equals(thrown.getSuppressed()[0].getMessage()), "suppressed 内容错误");

        // close 顺序：先 b 后 a——通过记录顺序再验证一次
        StringBuilder order = new StringBuilder();
        try (AutoCloseable x = () -> order.append("x");
             AutoCloseable y = () -> order.append("y")) {
            order.append("body;");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        check(order.toString().equals("body;yx"), "关闭顺序应为逆序: " + order);

        // 受检异常必须声明或捕获；运行时异常不强制（编译期特性已在签名体现）
        boolean caught = false;
        try {
            openAndFail();
        } catch (Exception e) {
            caught = e instanceof IOException;
        }
        check(caught, "受检异常应可被捕获");

        System.out.println("PASS ExceptionsDemo: cause chain, try-with-resources, suppressed, close order");
    }
}