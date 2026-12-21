import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SecurityDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record User(String id, String role, String passwordHash) {}

    static final class AuthService {
        final Map<String, User> users = new LinkedHashMap<>();
        final Map<String, String> tokens = new LinkedHashMap<>(); // token -> userId
        private int tokenSeq;
        final StringBuilder auditLog = new StringBuilder();

        static String hash(String password) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(password.getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) hex.append(String.format("%02x", b));
                return hex.toString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        User register(String id, String role, String password) {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("id required");
            if (password == null || password.length() < 8) throw new IllegalArgumentException("password too short");
            if (users.containsKey(id)) throw new IllegalArgumentException("duplicate user");
            User user = new User(id, role, hash(password));
            users.put(id, user);
            return user;
        }

        String login(String id, String password) {
            User user = users.get(id);
            if (user == null || !MessageDigest.isEqual(
                    user.passwordHash().getBytes(StandardCharsets.UTF_8),
                    hash(password).getBytes(StandardCharsets.UTF_8))) {
                audit("LOGIN_FAILED user=" + id);
                throw new SecurityException("INVALID_CREDENTIALS");
            }
            String token = "t" + (++tokenSeq);
            tokens.put(token, id);
            audit("LOGIN_OK user=" + id);
            return token;
        }

        /** 认证：token 无效 → 401；认证通过后判断资源归属 → 越权 403。 */
        String orderAccess(String token, String orderOwnerId) {
            String caller = tokens.get(token);
            if (caller == null) {
                audit("UNAUTHENTICATED path=/orders");
                throw new UnauthenticatedException("UNAUTHORIZED");
            }
            if (!caller.equals(orderOwnerId)) {
                audit("FORBIDDEN user=" + caller + " owner=" + orderOwnerId);
                throw new SecurityException("FORBIDDEN");
            }
            audit("ALLOWED user=" + caller + " owner=" + orderOwnerId);
            return "ORDER_CONTENT";
        }

        void audit(String line) { auditLog.append(line).append('\n'); }
    }

    static final class UnauthenticatedException extends RuntimeException {
        UnauthenticatedException(String message) { super(message); }
    }

    public static void main(String[] args) {
        AuthService auth = new AuthService();
        auth.register("alice", "USER", "password123");
        boolean shortPassword = false;
        try { auth.register("bob", "USER", "123"); } catch (IllegalArgumentException expected) { shortPassword = true; }
        check(shortPassword, "短密码应被拒绝");

        // 密码只存哈希，不存明文；日志不包含明文密码
        User stored = auth.users.get("alice");
        check(!stored.passwordHash().equals("password123") && stored.passwordHash().length() == 64, "应存储哈希");
        check(!auth.auditLog.toString().contains("password123"), "日志不应包含明文密码");

        // 登录校验：错误密码失败
        boolean badLogin = false;
        try { auth.login("alice", "wrong-password"); } catch (SecurityException expected) { badLogin = true; }
        check(badLogin, "错误密码应失败");
        check(!auth.auditLog.toString().contains("wrong-password"), "失败日志不应包含明文密码");

        String token = auth.login("alice", "password123");
        check(token != null, "正确密码应登录成功");

        // 鉴权在服务端：无 token → 401；越权 → 403；本人 → 允许
        boolean unauth = false;
        try { auth.orderAccess(null, "O1"); } catch (UnauthenticatedException expected) { unauth = true; }
        check(unauth, "无 token 应未认证");

        boolean forbidden = false;
        try { auth.orderAccess(token, "O1"); } catch (SecurityException expected) { forbidden = true; }
        check(forbidden, "非本人资源应 403");

        check("ORDER_CONTENT".equals(auth.orderAccess(token, "alice")), "本人应允许访问");

        // 权限模型：角色与资源归属同时校验（这里用 owner 比较模拟）
        check(auth.auditLog.toString().contains("FORBIDDEN"), "越权应记录审计");
        check(auth.auditLog.toString().contains("UNAUTHENTICATED"), "未认证应记录审计");
        check(auth.auditLog.toString().contains("ALLOWED"), "允许访问应记录审计");

        // 令牌泄露风险：token 不应出现在响应外的地方；这里只验证 token 映射到用户
        check(auth.tokens.get(token).equals("alice"), "token 映射错误");

        System.out.println("PASS SecurityDemo: hashed password, 401/403/allow, server-side authz, audit without secrets");
    }
}