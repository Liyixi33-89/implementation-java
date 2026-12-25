package seckill;

/**
 * 网关限流器抽象：
 * - 不传 key 时是「全局桶」（跨网关实例共享的 Redis 令牌桶或本地窗口）；
 * - 传入 key（如 userId）时是「按 key 维度限流」（每个用户各自一个桶）。
 */
public interface RateLimiter {
    /** 全局：本次请求是否放行。 */
    boolean allow();

    /** 按维度限流：key 可为 userId（每用户独立桶）。默认退化为全局 allow()。 */
    default boolean allow(String key) {
        return allow();
    }

    /** 按维度限流并指定该维度的阈值（每接口/每 IP 等各自阈值）。默认退化为 allow(key)。 */
    default boolean allow(String key, int limitPerSecond) {
        return allow(key);
    }

    /** 门禁入口：接口契约自检。 */
    static void main(String[] args) {
        RateLimiter always = () -> true;
        RateLimiter never = () -> false;
        if (!always.allow() || never.allow()) throw new AssertionError("RateLimiter 契约错误");
        if (!always.allow("u1")) throw new AssertionError("默认 allow(key) 应退化为 allow()");
        System.out.println("SKIP seckill.RateLimiter: 接口，实现见本地窗口/RedisTokenBucketRateLimiter");
        System.out.println("PASS seckill.RateLimiter: interface contract self-check");
    }
}
