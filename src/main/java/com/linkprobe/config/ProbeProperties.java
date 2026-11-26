package com.linkprobe.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 探测资源与限流的启动配置，非法参数会使应用在启动阶段失败。
 *
 * @param concurrency 同一实例同时执行的目标数，与令牌桶的提交速率分别控制
 * @param dnsConcurrency 独立 DNS 解析线程数，防止慢解析占满探测线程资源
 * @param queueCapacity 数据库中 QUEUED + RUNNING 目标数上限，不包含历史结果
 * @param leaseSeconds 单次领取的租约秒数，应大于最大单目标探测耗时
 * @param maxAttempts 租约过期后允许的最多领取次数，正常探测失败不自动重试
 * @param rateLimit 未在数据库保存配置时使用的令牌桶初始参数
 */
@Validated
@ConfigurationProperties(prefix = "probe")
public record ProbeProperties(
        @Min(1) @Max(256) int concurrency,
        @Min(1) @Max(32) int dnsConcurrency,
        @Min(100) int queueCapacity,
        @Min(10) @Max(3600) int leaseSeconds,
        @Min(1) @Max(10) int maxAttempts,
        @Valid RateLimit rateLimit) {
    /** 每个目标消耗一个令牌；补充速率与突发容量均独立于执行并发数。 */
    public record RateLimit(@Min(1) @Max(100000) int permitsPerSecond,
                            @Min(1) @Max(100000) int burstCapacity) {}
}
