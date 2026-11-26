package com.linkprobe.service;

import com.linkprobe.api.ApiException;
import com.linkprobe.api.CreateProbeRequest;
import com.linkprobe.domain.ProbeModels.AcceptedTask;
import com.linkprobe.domain.ProbeModels.TaskView;
import com.linkprobe.domain.ProbeModels.TaskSummary;
import java.util.List;
import com.linkprobe.persistence.ProbeRepository;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 编排 HTTP 提交流程：校验后的请求先消费令牌，再通过仓储事务整批入队。 */
@Service
public class ProbeService {
    private final ProbeRepository repository;
    private final TokenBucket limiter;

    @Autowired
    public ProbeService(ProbeRepository repository, RateLimitService rateLimitService) {
        this(repository, rateLimitService.bucket());
    }

    ProbeService(ProbeRepository repository, TokenBucket limiter) {
        this.repository = repository;
        this.limiter = limiter;
    }

    public AcceptedTask submit(CreateProbeRequest request) {
        // 按目标数收费，而非按 HTTP 请求数收费，避免大批次绕过提交速率限制。
        int retry = limiter.acquire(request.targets().size());
        if (retry == TokenBucket.EXCEEDS_CAPACITY) {
            // 这种拒绝需要改变请求大小或容量配置，不能误导调用方只等待重试。
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "BATCH_EXCEEDS_CAPACITY",
                    "Batch exceeds bucket capacity; split it or increase burst capacity");
        }
        if (retry > 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                    "Target submission rate exceeded; retry later", retry);
        }
        // 通过限流后若队列已满或写库失败，额度也不退还，约束故障期间的重试压力。
        return repository.create(request);
    }

    public TaskView find(UUID id) {
        return repository.find(id).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND", "Probe task not found"));
    }

    public List<TaskSummary> recent(int limit) {
        if (limit < 1 || limit > 50) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "limit must be between 1 and 50");
        }
        return repository.recent(limit);
    }

    public TokenBucket.Snapshot rateLimitSnapshot() { return limiter.snapshot(); }
}
