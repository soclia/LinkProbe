package com.linkprobe.persistence;

import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 保存唯一一份全局提交配置；id 固定为 1，当前实现由单应用实例使用。 */
@Repository
public class RateLimitRepository {
    private final JdbcTemplate jdbc;

    public RateLimitRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Settings(int permitsPerSecond, int burstCapacity, Instant updatedAt) {}

    public Optional<Settings> find() {
        // 不预置数据库记录，使环境变量能作为首次启动的默认值。
        return jdbc.query("SELECT * FROM probe_rate_limit_settings WHERE id = 1", (rs, row) ->
                new Settings(rs.getInt("permits_per_second"), rs.getInt("burst_capacity"),
                        rs.getTimestamp("updated_at").toInstant())).stream().findFirst();
    }

    public Settings save(int permitsPerSecond, int burstCapacity) {
        // 单条 UPSERT 原子插入或更新，避免先查询再写入产生主键竞争。
        return jdbc.queryForObject("""
                INSERT INTO probe_rate_limit_settings(id, permits_per_second, burst_capacity)
                VALUES (1, ?, ?)
                ON CONFLICT (id) DO UPDATE SET permits_per_second = EXCLUDED.permits_per_second,
                    burst_capacity = EXCLUDED.burst_capacity, updated_at = clock_timestamp()
                RETURNING permits_per_second, burst_capacity, updated_at
                """, (rs, row) -> new Settings(rs.getInt("permits_per_second"), rs.getInt("burst_capacity"),
                        rs.getTimestamp("updated_at").toInstant()), permitsPerSecond, burstCapacity);
    }
}
