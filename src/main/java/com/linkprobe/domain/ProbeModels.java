package com.linkprobe.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 不可变的数据载体，分别描述接口响应、数据库领取凭据和单次探测结果。 */
public final class ProbeModels {
    private ProbeModels() {}

    /** 成功入队的批次回执，total 为目标数。 */
    public record AcceptedTask(UUID taskId, String status, int total, Instant createdAt) {}

    /** 批次状态由目标状态推导；COMPLETED 包含成功和失败，全部终结才有 completedAt。 */
    public record TaskView(UUID taskId, String status, int timeoutMs, int total, int completed,
                           int succeeded, int failed, Instant createdAt, Instant completedAt,
                           List<TargetView> targets) {}

    /**
     * index 从 0 开始，保留输入顺序。status 是执行状态，outcome 是最终网络结果。
     * durationMs 包含 DNS 与建连，不含排队；attempts 是领取次数，leaseUntil 仅执行中有值。
     */
    public record TargetView(int index, String host, int port, String status, String outcome,
                             String resolvedIp, Long durationMs, String errorMessage, int attempts,
                             Instant startedAt, Instant completedAt, Instant leaseUntil) {}

    /** 历史列表摘要，不携带每个目标的完整结果。 */
    public record TaskSummary(UUID taskId, String status, int timeoutMs, int total, int completed,
                              int succeeded, int failed, Instant createdAt, Instant completedAt) {}

    /** 全库统计：成功/失败为累计历史数量，queued/running 为当前未完成目标数。 */
    public record QueueStats(long taskCount, long targetCount, long queued, long running, long succeeded, long failed) {}

    /** owner + attempts 组成结果写回凭据，过期旧工作线程不能覆盖新尝试的结果。 */
    public record ClaimedTarget(long id, UUID taskId, String host, int port, int timeoutMs,
                                UUID owner, int attempts) {}

    /** 单次执行结果；OPEN 仅表示 TCP 建连成功，不验证业务协议或账号密码。 */
    public record ProbeResult(String outcome, String resolvedIp, long durationMs, String errorMessage) {
        public boolean succeeded() {
            return "OPEN".equals(outcome);
        }
    }
}
