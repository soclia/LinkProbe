package com.linkprobe.api;

import com.linkprobe.config.ProbeProperties;
import com.linkprobe.domain.ProbeModels.QueueStats;
import com.linkprobe.persistence.ProbeRepository;
import com.linkprobe.service.ProbeService;
import com.linkprobe.service.TokenBucket;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 页面使用的只读运行信息；不返回数据库凭证，队列数据按目标状态统计。 */
@RestController
public class SystemController {
    // 每次应用启动生成新值，可用于区分应用实例，而非将任务缓存误认为重启后数据。
    private final UUID instanceId = UUID.randomUUID();
    private final Instant startedAt = Instant.now();
    private final ProbeProperties properties;
    private final ProbeRepository repository;
    private final ProbeService service;

    public SystemController(ProbeProperties properties, ProbeRepository repository, ProbeService service) {
        this.properties = properties;
        this.repository = repository;
        this.service = service;
    }

    public record SystemView(UUID instanceId, Instant startedAt, Instant observedAt, String javaVersion,
                             int concurrency, int queueCapacity, int leaseSeconds, int maxAttempts,
                             TokenBucket.Snapshot rateLimit, QueueStats queue) {}

    @GetMapping("/api/v1/system")
    public ResponseEntity<SystemView> system() {
        // 令牌余量是实时状态，禁用 HTTP 缓存以避免页面显示过期额度。
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SystemView(instanceId,
                startedAt, Instant.now(), System.getProperty("java.version"), properties.concurrency(),
                properties.queueCapacity(), properties.leaseSeconds(), properties.maxAttempts(),
                service.rateLimitSnapshot(), repository.stats()));
    }
}
