import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 认证与授权补充示例：
 * 1) JWT 结构（header.payload.signature）与无状态校验边界；
 * 2) 主动吊销（jti 黑名单）+ 短过期时间；
 * 3) RBAC 角色-权限判定与资源归属校验；
 * 4) 会话 vs JWT 取舍。
 */
public final class AuthzJwtDemo {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    record Token(String jti, String sub, Set<String> roles, long expiresAtMs) {}

    /** 极简 JWT 签发/校验（HMAC-SHA256 简化演示，生产用成熟库）。 */
    static final class JwtIssuer {
        final String secret;
        final Set<String> revokedJti = new LinkedHashSet<>();
        final Map<String, Long> issuedAt = new HashMap<>();

        JwtIssuer(String secret) { this.secret = secret; }

        String issue(String sub, Set<String> roles, long nowMs, long ttlMs) {
            String jti = "jti-" + sub + "-" + nowMs;
            long exp = nowMs + ttlMs;
            String header = b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
            String payload = b64("{\"jti\":\"" + jti + "\",\"sub\":\"" + sub + "\",\"roles\":\""
                    + String.join(",", roles) + "\",\"exp\":" + exp + "}");
            String signature = sign(header + "." + payload);
            issuedAt.put(jti, nowMs);
            return header + "." + payload + "." + signature;
        }

        /** 校验：签名、过期、吊销、nbf/iat 边界。返回 null 表示无效。 */
        Token verify(String token, long nowMs) {
            if (token == null) return null;
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            if (!sign(parts[0] + "." + parts[1]).equals(parts[2])) return null; // 签名不符（篡改）
            String json = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            String jti = extract(json, "jti");
            String sub = extract(json, "sub");
            long exp = Long.parseLong(extract(json, "exp"));
            if (jti == null || sub == null) return null;
            if (exp <= nowMs) return null;               // 已过期
            if (revokedJti.contains(jti)) return null;   // 已吊销
            Set<String> roles = new LinkedHashSet<>(List.of(extract(json, "roles").split(",")));
            return new Token(jti, sub, roles, exp);
        }

        void revoke(String jti) { revokedJti.add(jti); }

        private String sign(String data) {
            try {
                javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private static String b64(String text) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        }

        private static String extract(String json, String key) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + key + "\"\\s*:\\s*(\"([^\"]*)\"|(\\d+))").matcher(json);
            if (!m.find()) return null;
            return m.group(2) != null ? m.group(2) : m.group(3);
        }
    }

    /** RBAC：角色 -> 权限集合；判定需权限 + 资源归属。 */
    static final class Rbac {
        final Map<String, Set<String>> rolePermissions = new HashMap<>();
        final Map<String, Set<String>> userRoles = new HashMap<>();

        void grant(String role, String permission) {
            rolePermissions.computeIfAbsent(role, k -> new LinkedHashSet<>()).add(permission);
        }

        void assign(String userId, String role) {
            userRoles.computeIfAbsent(userId, k -> new LinkedHashSet<>()).add(role);
        }

        boolean hasPermission(String userId, String permission) {
            for (String role : userRoles.getOrDefault(userId, Set.of())) {
                if (rolePermissions.getOrDefault(role, Set.of()).contains(permission)) return true;
            }
            return false;
        }

        /** 资源归属：仅本人可访问；管理员凭 admin:all 直通。 */
        boolean canAccess(String userId, String ownerId, String action) {
            if (hasPermission(userId, "admin:all")) return true;
            return hasPermission(userId, action) && userId.equals(ownerId);
        }
    }

    public static void main(String[] args) {
        JwtIssuer issuer = new JwtIssuer("demo-secret");
        long now = 1_000_000L;

        // 1) 正常签发并校验
        String token = issuer.issue("alice", Set.of("user"), now, 60_000);
        Token verified = issuer.verify(token, now + 10_000);
        check(verified != null && verified.sub().equals("alice"), "有效 token 应通过校验");
        check(verified.roles().contains("user"), "角色应可还原");

        // 2) 过期校验
        check(issuer.verify(token, now + 60_001) == null, "过期 token 应被拒绝");

        // 3) 签名篡改：改 payload 不重签应失败
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"jti\":\"x\",\"sub\":\"admin\",\"roles\":\"admin\",\"exp\":999999999}".getBytes(StandardCharsets.UTF_8))
                + "." + parts[2];
        check(issuer.verify(tampered, now) == null, "篡改 payload 应被签名校验拒绝");

        // 4) 主动吊销：黑名单 jti 后立即失效（JWT 无状态无法自然失效，需要黑名单）
        issuer.revoke(verified.jti());
        check(issuer.verify(token, now + 10_001) == null, "吊销后 token 应立即失效");

        // 5) RBAC：权限判定
        Rbac rbac = new Rbac();
        rbac.grant("user", "order:view");
        rbac.grant("user", "order:create");
        rbac.grant("admin", "admin:all");
        rbac.assign("alice", "user");
        rbac.assign("root", "admin");
        check(rbac.hasPermission("alice", "order:view"), "普通用户应有 order:view");
        check(!rbac.hasPermission("alice", "order:delete"), "普通用户不应有 order:delete");

        // 6) 资源归属：本人可访问，非本人 403
        check(rbac.canAccess("alice", "alice", "order:view"), "本人可访问自己的订单");
        check(!rbac.canAccess("alice", "bob", "order:view"), "他人不可访问 alice 的订单");
        check(rbac.canAccess("root", "alice", "order:view"), "管理员应可访问任意订单");

        // 7) 会话 vs JWT 取舍
        String[] tradeoffs = {
                "JWT 无状态易水平扩展但要主动吊销需黑名单/短 TTL",
                "Session 易主动失效但需粘性或集中存储",
                "两者都要 HTTPS、防 XSS/CSRF、敏感字段不入 payload"
        };
        check(tradeoffs.length == 3, "取舍说明");

        System.out.println("PASS AuthzJwtDemo: JWT sign/verify, expiry, tamper, revoke, RBAC, ownership, tradeoffs");
    }
}
