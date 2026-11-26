package com.linkprobe.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 一个 HTTP 请求对应一个批次。先校验整批参数，再限流、原子入库，避免部分接收。
 * timeoutMs 的预算按目标分别计算，覆盖 DNS 与 TCP 建连，排队时间不计入。
 */
public record CreateProbeRequest(
        @NotNull @Size(min = 1, max = 100) List<@NotNull @Valid Target> targets,
        @Min(100) @Max(5000) Integer timeoutMs) {
    public int effectiveTimeoutMs() {
        // 未提供超时或显式传 null 时，统一采用 1000ms 默认值。
        return timeoutMs == null ? 1000 : timeoutMs;
    }

    /** 目标为主机名/IP 与端口，不是 HTTP URL；IPv6 在接口中使用无方括号形式。 */
    public record Target(
            @NotBlank @Size(max = 253)
            @Pattern(regexp = "(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*\\.?|[0-9a-f]*:[0-9a-f:]+",
                    message = "must be a hostname, IPv4 or unbracketed IPv6 address without scheme/path")
            String host,
            @NotNull @Min(1) @Max(65535) Integer port) {}
}
