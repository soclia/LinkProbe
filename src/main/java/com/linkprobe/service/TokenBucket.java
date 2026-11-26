package com.linkprobe.service;

import java.util.function.LongSupplier;

/**
 * 线程安全的令牌桶，控制目标的接收速度，不控制同时执行的探测数量。
 * 一个目标消耗一个令牌；按单调时钟的时间差补充额度，无需定时补充线程。
 */
public final class TokenBucket {
    /** 批次大于桶容量，等待也无法满足，调用方应拆分请求或调大容量。 */
    public static final int EXCEEDS_CAPACITY = -1;
    private int capacity;
    private int permitsPerSecond;
    private final LongSupplier clock;
    // 保留小数额度，支持每半秒补充 1 个等非整秒场景；展示时再截断。
    private double tokens;
    private long lastRefill;

    public TokenBucket(int capacity, int permitsPerSecond) {
        this(capacity, permitsPerSecond, System::nanoTime);
    }

    TokenBucket(int capacity, int permitsPerSecond, LongSupplier clock) {
        // 将时间来源与额度计算分开，实际运行使用 System.nanoTime 单调时钟。
        if (capacity < 1 || permitsPerSecond < 1) throw new IllegalArgumentException("Limits must be positive");
        this.capacity = capacity;
        this.permitsPerSecond = permitsPerSecond;
        this.clock = clock;
        this.tokens = capacity;
        this.lastRefill = clock.getAsLong();
    }

    /**
     * 整批原子扣费：返回 0 表示通过，-1 表示批次超过桶容量，正数为建议等待秒数。
     * 补充、检查、扣减使用同一把锁，避免并发请求重复消费同一份额度。
     */
    public synchronized int acquire(int permits) {
        if (permits < 1) throw new IllegalArgumentException("Invalid permit count");
        if (permits > capacity) return EXCEEDS_CAPACITY;
        refill();
        if (tokens >= permits) {
            tokens -= permits;
            return 0;
        }
        return Math.max(1, (int) Math.ceil((permits - tokens) / permitsPerSecond));
    }

    public record Snapshot(int capacity, int permitsPerSecond, double availableTokens) {}

    public synchronized Snapshot snapshot() {
        refill();
        return new Snapshot(capacity, permitsPerSecond, Math.floor(tokens * 10) / 10);
    }

    /** 按旧速率结算已过时间，再应用新配置；保存配置不赠送额度，避免借此绕过限流。 */
    public synchronized void reconfigure(int capacity, int permitsPerSecond) {
        if (capacity < 1 || permitsPerSecond < 1) throw new IllegalArgumentException("Limits must be positive");
        refill();
        this.capacity = capacity;
        this.permitsPerSecond = permitsPerSecond;
        tokens = Math.min(tokens, capacity);
    }

    private void refill() {
        // nanoTime 不受系统时间回拨影响；超出桶容量的额度直接丢弃。
        long now = clock.getAsLong();
        tokens = Math.min(capacity, tokens + Math.max(0L, now - lastRefill) / 1_000_000_000.0 * permitsPerSecond);
        lastRefill = now;
    }
}
