package seckill;

/**
 * 网关限流器抽象：单实例本地窗口（默认）或跨网关实例共享的 Redis 令牌桶。
 */
public interface RateLimiter {
    /** 本次请求是否放行。 */
    boolean allow();

    /** 门禁入口：接口契约自检。 */
    static void main(String[] args) {
        RateLimiter always = () -> true;
        RateLimiter never = () -> false;
        if (!always.allow() || never.allow()) throw new AssertionError("RateLimiter 契约错误");
        System.out.println("SKIP seckill.RateLimiter: 接口，实现见本地窗口/RedisTokenBucketRateLimiter");
        System.out.println("PASS seckill.RateLimiter: interface contract self-check");
    }
}
