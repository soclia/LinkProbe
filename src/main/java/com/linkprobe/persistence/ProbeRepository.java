package com.linkprobe.persistence;

import com.linkprobe.api.ApiException;
import com.linkprobe.api.CreateProbeRequest;
import com.linkprobe.config.ProbeProperties;
import com.linkprobe.domain.ProbeModels.AcceptedTask;
import com.linkprobe.domain.ProbeModels.ClaimedTarget;
import com.linkprobe.domain.ProbeModels.ProbeResult;
import com.linkprobe.domain.ProbeModels.TargetView;
import com.linkprobe.domain.ProbeModels.TaskView;
import com.linkprobe.domain.ProbeModels.TaskSummary;
import com.linkprobe.domain.ProbeModels.QueueStats;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 任务与结果持久化，同时利用 PostgreSQL 行锁实现可恢复的轻量任务队列。 */
@Repository
public class ProbeRepository {
    private final JdbcTemplate jdbc;
    private final ProbeProperties properties;

    public ProbeRepository(JdbcTemplate jdbc, ProbeProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    /** 在一个事务中检查容量并插入父任务及全部目标，失败则整批回滚。 */
    @Transactional
    public AcceptedTask create(CreateProbeRequest request) {
        // 所有实例使用同一事务锁键串行检查容量，避免并发请求一起看到相同余量后超收。
        // 此锁只约束入队，探测执行和完成写回不持有它；事务结束自动释放。
        jdbc.query("SELECT pg_advisory_xact_lock(814326591)", (rs, row) -> 0);
        Long pending = jdbc.queryForObject(
                "SELECT count(*) FROM probe_target WHERE status IN ('QUEUED', 'RUNNING')", Long.class);
        if (pending + request.targets().size() > properties.queueCapacity()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "QUEUE_FULL", "Probe queue is full", 1);
        }
        UUID id = UUID.randomUUID();
        Instant created = jdbc.queryForObject(
                "INSERT INTO probe_task(id, timeout_ms) VALUES (?, ?) RETURNING created_at",
                (rs, row) -> instant(rs, "created_at"), id, request.effectiveTimeoutMs());
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < request.targets().size(); i++) {
            var target = request.targets().get(i);
            rows.add(new Object[]{id, i, target.host(), target.port()});
        }
        jdbc.batchUpdate("INSERT INTO probe_target(task_id, position, host, port) VALUES (?, ?, ?, ?)", rows);
        return new AcceptedTask(id, "QUEUED", rows.size(), created);
    }

    public Optional<TaskView> find(UUID id) {
        // 一条 SQL 使用同一语句快照，避免并发写回导致列表结果与汇总进度不一致。
        return jdbc.query("""
                SELECT t.id AS task_id, t.timeout_ms, t.created_at, p.position, p.host, p.port,
                       p.status, p.outcome, p.resolved_ip, p.duration_ms, p.error_message,
                       p.attempts, p.started_at, p.completed_at, p.lease_until
                FROM probe_task t JOIN probe_target p ON p.task_id = t.id
                WHERE t.id = ? ORDER BY p.position
                """, rs -> {
            if (!rs.next()) return Optional.empty();
            int timeoutMs = rs.getInt("timeout_ms");
            Instant createdAt = instant(rs, "created_at");
            List<TargetView> targets = new ArrayList<>();
            do {
                targets.add(new TargetView(rs.getInt("position"), rs.getString("host"), rs.getInt("port"),
                        rs.getString("status"), rs.getString("outcome"), rs.getString("resolved_ip"),
                        (Long) rs.getObject("duration_ms"), rs.getString("error_message"), rs.getInt("attempts"),
                        instant(rs, "started_at"), instant(rs, "completed_at"), instant(rs, "lease_until")));
            } while (rs.next());
            // 父任务不重复保存状态和计数，直接根据目标终态推导，减少并发更新冲突。
            int succeeded = (int) targets.stream().filter(t -> "SUCCEEDED".equals(t.status())).count();
            int failed = (int) targets.stream().filter(t -> "FAILED".equals(t.status())).count();
            int completed = succeeded + failed;
            String status = completed == targets.size() ? "COMPLETED"
                    : targets.stream().anyMatch(t -> t.attempts() > 0) ? "RUNNING" : "QUEUED";
            Instant finished = completed == targets.size()
                    ? targets.stream().map(TargetView::completedAt).max(Comparator.naturalOrder()).orElse(null) : null;
            return Optional.of(new TaskView(id, status, timeoutMs, targets.size(), completed,
                    succeeded, failed, createdAt, finished, List.copyOf(targets)));
        }, id);
    }

    public List<TaskSummary> recent(int limit) {
        // 先限制父任务数量再关联目标，避免先展开整个历史目标集后再截断。
        return jdbc.query("""
                WITH recent AS (
                    SELECT * FROM probe_task ORDER BY created_at DESC, id DESC LIMIT ?
                )
                SELECT t.id, t.timeout_ms, t.created_at, count(*) AS total,
                    count(*) FILTER (WHERE p.status = 'SUCCEEDED') AS succeeded,
                    count(*) FILTER (WHERE p.status = 'FAILED') AS failed,
                    bool_or(p.attempts > 0) AS started, max(p.completed_at) AS completed_at
                FROM recent t JOIN probe_target p ON p.task_id = t.id
                GROUP BY t.id, t.timeout_ms, t.created_at ORDER BY t.created_at DESC, t.id DESC
                """, (rs, row) -> {
            int total = rs.getInt("total"), succeeded = rs.getInt("succeeded"), failed = rs.getInt("failed");
            boolean done = succeeded + failed == total;
            return new TaskSummary(rs.getObject("id", UUID.class), done ? "COMPLETED"
                    : rs.getBoolean("started") ? "RUNNING" : "QUEUED", rs.getInt("timeout_ms"),
                    total, succeeded + failed, succeeded, failed, instant(rs, "created_at"),
                    done ? instant(rs, "completed_at") : null);
        }, limit);
    }

    public QueueStats stats() {
        return jdbc.queryForObject("""
                SELECT count(DISTINCT task_id) AS task_count, count(*) AS target_count,
                    count(*) FILTER (WHERE status = 'QUEUED') AS queued,
                    count(*) FILTER (WHERE status = 'RUNNING') AS running,
                    count(*) FILTER (WHERE status = 'SUCCEEDED') AS succeeded,
                    count(*) FILTER (WHERE status = 'FAILED') AS failed
                FROM probe_target
                """, (rs, row) -> new QueueStats(rs.getLong("task_count"), rs.getLong("target_count"),
                rs.getLong("queued"), rs.getLong("running"), rs.getLong("succeeded"), rs.getLong("failed")));
    }

    public Optional<ClaimedTarget> claimNext(UUID owner) {
        // 选行、上锁、写入领取者和租约在同一 SQL 中完成；其他消费者跳过已锁定行。
        // 过期 RUNNING 可再次领取，attempts 随领取次数递增，正常失败的终态不会重试。
        var claimed = jdbc.query("""
                WITH candidate AS (
                    SELECT id FROM probe_target
                    WHERE status = 'QUEUED'
                       OR (status = 'RUNNING' AND lease_until < clock_timestamp() AND attempts < ?)
                    ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 1
                ), claimed AS (
                    UPDATE probe_target p
                    SET status = 'RUNNING', owner = ?, attempts = attempts + 1,
                        started_at = clock_timestamp(),
                        lease_until = clock_timestamp() + (? * interval '1 second')
                    FROM candidate c WHERE p.id = c.id RETURNING p.*
                )
                SELECT c.*, t.timeout_ms FROM claimed c JOIN probe_task t ON t.id = c.task_id
                """, (rs, row) -> new ClaimedTarget(rs.getLong("id"), rs.getObject("task_id", UUID.class),
                rs.getString("host"), rs.getInt("port"), rs.getInt("timeout_ms"), owner, rs.getInt("attempts")),
                properties.maxAttempts(), owner, properties.leaseSeconds());
        return claimed.stream().findFirst();
    }

    public boolean complete(ClaimedTarget target, ProbeResult result) {
        // owner + attempts 是写回隔离凭据；即使是同一 owner 的旧尝试也不能覆盖新结果。
        return jdbc.update("""
                UPDATE probe_target SET status = ?, outcome = ?, resolved_ip = ?, duration_ms = ?,
                    error_message = ?, completed_at = clock_timestamp(), owner = NULL, lease_until = NULL
                WHERE id = ? AND status = 'RUNNING' AND owner = ? AND attempts = ?
                """, result.succeeded() ? "SUCCEEDED" : "FAILED", result.outcome(), result.resolvedIp(),
                result.durationMs(), result.errorMessage(), target.id(), target.owner(), target.attempts()) == 1;
    }

    public int expireExhaustedLeases() {
        // 多次丢失工作进程后终结任务，避免永远停留在 RUNNING。
        return jdbc.update("""
                UPDATE probe_target SET status = 'FAILED', outcome = 'WORKER_LOST',
                    error_message = 'Worker lease expired too many times',
                    completed_at = clock_timestamp(), owner = NULL, lease_until = NULL
                WHERE status = 'RUNNING' AND lease_until < clock_timestamp() AND attempts >= ?
                """, properties.maxAttempts());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
