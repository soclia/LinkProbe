package com.linkprobe.api;

import com.linkprobe.service.RateLimitService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 单实例令牌桶的配置接口：参数校验通过后，持久化保存并立即应用。 */
@RestController
@RequestMapping("/api/v1/rate-limit")
public class RateLimitController {
    private final RateLimitService service;

    public RateLimitController(RateLimitService service) { this.service = service; }

    /** permitsPerSecond 为每秒补充额度，burstCapacity 为最多累积的额度。 */
    public record UpdateRequest(@NotNull @Min(1) @Max(100000) Integer permitsPerSecond,
                                @NotNull @Min(1) @Max(100000) Integer burstCapacity) {}

    @GetMapping
    public ResponseEntity<RateLimitService.Configuration> get() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.configuration());
    }

    @PutMapping
    public ResponseEntity<RateLimitService.Configuration> update(@Valid @RequestBody UpdateRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.update(request.permitsPerSecond(), request.burstCapacity()));
    }
}
