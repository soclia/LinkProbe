package com.linkprobe.service;

import com.linkprobe.config.ProbeProperties;
import com.linkprobe.persistence.RateLimitRepository;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** 管理单实例运行配置；参数持久化到数据库，实时令牌余量仍保存在当前进程中。 */
@Service
public class RateLimitService {
    private final RateLimitRepository repository;
    private final TokenBucket bucket;
    private Instant updatedAt;

    public RateLimitService(RateLimitRepository repository, ProbeProperties properties) {
        this.repository = repository;
        var saved = repository.find();
        // 页面保存过配置后，以数据库为准；首次启动才使用 YAML/环境变量默认值。
        int capacity = saved.map(RateLimitRepository.Settings::burstCapacity).orElse(properties.rateLimit().burstCapacity());
        int rate = saved.map(RateLimitRepository.Settings::permitsPerSecond).orElse(properties.rateLimit().permitsPerSecond());
        this.bucket = new TokenBucket(capacity, rate);
        this.updatedAt = saved.map(RateLimitRepository.Settings::updatedAt).orElse(null);
    }

    public record Configuration(int permitsPerSecond, int burstCapacity, double availableTokens, Instant updatedAt) {}

    public synchronized Configuration configuration() {
        var snapshot = bucket.snapshot();
        return new Configuration(snapshot.permitsPerSecond(), snapshot.capacity(), snapshot.availableTokens(), updatedAt);
    }

    public synchronized Configuration update(int permitsPerSecond, int burstCapacity) {
        // 同步锁串行处理配置更新，防止写库顺序与内存生效顺序不一致。
        // 先完成持久化；写库失败则保持原运行参数，调用方收到失败也不会产生半更新。
        var saved = repository.save(permitsPerSecond, burstCapacity);
        bucket.reconfigure(saved.burstCapacity(), saved.permitsPerSecond());
        updatedAt = saved.updatedAt();
        return configuration();
    }

    TokenBucket bucket() { return bucket; }
}
