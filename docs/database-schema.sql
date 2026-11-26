-- LinkProbe 业务表结构参考（对应 Flyway V1~V5）
-- 供阅读或在空 schema 中验证；正式应用启动仍由 Flyway 管理迁移。
-- 一个批次包含多个目标，实时队列与历史结果共用目标表。

-- 1. 批次与目标：事务内整批创建，目标状态驱动批次进度。
CREATE TABLE probe_task (
    id UUID PRIMARY KEY,
    timeout_ms INTEGER NOT NULL CHECK (timeout_ms BETWEEN 100 AND 5000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE probe_target (
    id BIGSERIAL PRIMARY KEY,
    task_id UUID NOT NULL REFERENCES probe_task(id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0),
    host VARCHAR(253) NOT NULL,
    port INTEGER NOT NULL CHECK (port BETWEEN 1 AND 65535),
    status VARCHAR(16) NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    outcome VARCHAR(32),
    resolved_ip VARCHAR(64),
    duration_ms BIGINT,
    error_message VARCHAR(256),
    attempts INTEGER NOT NULL DEFAULT 0,
    owner UUID,
    lease_until TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    UNIQUE (task_id, position)
);

CREATE INDEX idx_probe_target_pending ON probe_target(id) WHERE status = 'QUEUED';
CREATE INDEX idx_probe_target_lease ON probe_target(lease_until) WHERE status = 'RUNNING';

-- 2. 最近任务索引：列表只读取指定数量的最新批次。
CREATE INDEX idx_probe_task_recent ON probe_task(created_at DESC, id DESC);

-- 3. 限流配置：保存参数，令牌余额留在运行进程内。
CREATE TABLE probe_rate_limit_settings (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    permits_per_second INTEGER NOT NULL CHECK (permits_per_second BETWEEN 1 AND 100000),
    burst_capacity INTEGER NOT NULL CHECK (burst_capacity BETWEEN 1 AND 100000),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

-- 4. 表、字段、约束和索引的中文说明（数据库元数据）。
-- 为已有业务表补齐可在数据库客户端查看的元数据注释。
-- 通过新增版本说明表结构，保留已执行过的 V1~V4，避免改变 Flyway 校验值。

COMMENT ON TABLE probe_task IS '探测批次：一次提交对应一个批次，执行状态和计数由所属目标推导';
COMMENT ON COLUMN probe_task.id IS '批次 UUID，提交成功后返回的 taskId，也是结果查询标识';
COMMENT ON COLUMN probe_task.timeout_ms IS '每个目标的超时预算，单位毫秒，范围 100~5000；包含 DNS 与 TCP 建连，不含排队及写库';
COMMENT ON COLUMN probe_task.created_at IS '批次入库时间；使用带时区时间戳，由数据库生成';

COMMENT ON TABLE probe_target IS '批次内的目标及结果，同时作为持久化待执行队列；租约恢复可能导致至少一次执行';
COMMENT ON COLUMN probe_target.id IS '目标记录自增主键，用于队列领取排序和精确写回结果';
COMMENT ON COLUMN probe_target.task_id IS '所属批次 UUID，关联 probe_task.id；删除批次时级联删除目标';
COMMENT ON COLUMN probe_target.position IS '输入列表内从 0 开始的序号；保持输入顺序，重复地址可占不同序号';
COMMENT ON COLUMN probe_target.host IS '探测主机名、IPv4 或无方括号 IPv6；不包含 URL 协议、路径或端口';
COMMENT ON COLUMN probe_target.port IS 'TCP 目标端口，范围 1~65535';
COMMENT ON COLUMN probe_target.status IS '执行状态：QUEUED 待领取、RUNNING 已领取、SUCCEEDED 可连接、FAILED 探测失败';
COMMENT ON COLUMN probe_target.outcome IS '探测结果：OPEN、REFUSED、TIMEOUT、DNS_ERROR、NETWORK_ERROR、DNS_BUSY、INTERRUPTED、INTERNAL_ERROR、WORKER_LOST；未终结时为空';
COMMENT ON COLUMN probe_target.resolved_ip IS '实际成功连接或最后尝试连接的 IP；解析失败或未执行时为空';
COMMENT ON COLUMN probe_target.duration_ms IS '本次 DNS 等待/解析及 TCP 建连耗时，单位毫秒；不含排队和写库，未探测时为空';
COMMENT ON COLUMN probe_target.error_message IS '失败原因摘要；成功或尚未产生失败结果时为空，不保存异常堆栈';
COMMENT ON COLUMN probe_target.attempts IS '领取次数，初始 0，每次领取或过期重领加 1；并非 Socket 建连尝试次数';
COMMENT ON COLUMN probe_target.owner IS '当前领取者 UUID，和 attempts 联合隔离旧工作线程的迟到结果；终结后清空';
COMMENT ON COLUMN probe_target.lease_until IS '当前领取租约的到期时间；RUNNING 过期后可重领或标记 WORKER_LOST，终结后清空';
COMMENT ON COLUMN probe_target.started_at IS '最近一次领取时间，恢复重领会覆盖此值';
COMMENT ON COLUMN probe_target.completed_at IS '目标进入 SUCCEEDED/FAILED 终态的数据库时间，未完成时为空';

COMMENT ON TABLE probe_rate_limit_settings IS '单实例提交限流的持久化参数，至多一行；未保存时使用环境默认值，不保存实时令牌余额';
COMMENT ON COLUMN probe_rate_limit_settings.id IS '固定为 1 的单行配置主键，避免出现多份当前配置';
COMMENT ON COLUMN probe_rate_limit_settings.permits_per_second IS '每秒补充的目标额度，范围 1~100000；一个目标消耗一个令牌，与执行并发数独立';
COMMENT ON COLUMN probe_rate_limit_settings.burst_capacity IS '桶内最多累积的令牌数，范围 1~100000；单批目标数不能超过此值';
COMMENT ON COLUMN probe_rate_limit_settings.updated_at IS '最近一次配置保存时间，应用重启后读取本表恢复参数';

COMMENT ON CONSTRAINT probe_task_timeout_ms_check ON probe_task IS '保证单目标超时在接口允许范围内，避免无界阻塞或无效超时';
COMMENT ON CONSTRAINT probe_target_task_id_fkey ON probe_target IS '目标必须归属一个批次，批次删除时清理其全部目标';
COMMENT ON CONSTRAINT probe_target_position_check ON probe_target IS '输入序号从 0 开始，禁止负数';
COMMENT ON CONSTRAINT probe_target_port_check ON probe_target IS '仅允许有效 TCP 端口号';
COMMENT ON CONSTRAINT probe_target_status_check ON probe_target IS '限制目标执行状态为四种合法状态，outcome 另存具体网络结果';
COMMENT ON CONSTRAINT probe_target_task_id_position_key ON probe_target IS '同一批次内输入序号唯一；相同主机和端口可作为独立输入重复探测';
COMMENT ON CONSTRAINT probe_rate_limit_settings_id_check ON probe_rate_limit_settings IS '固定 id=1，配合主键将当前配置限制为至多一行';
COMMENT ON CONSTRAINT probe_rate_limit_settings_permits_per_second_check ON probe_rate_limit_settings IS '令牌补充速率必须为 1~100000 的整数';
COMMENT ON CONSTRAINT probe_rate_limit_settings_burst_capacity_check ON probe_rate_limit_settings IS '桶容量必须为 1~100000 的整数，允许小容量演示';

COMMENT ON INDEX idx_probe_target_pending IS '仅索引 QUEUED 目标，按自增主键领取，减少历史结果对队列扫描的影响';
COMMENT ON INDEX idx_probe_target_lease IS '仅索引 RUNNING 的租约到期时间，供过期重领及失败终结使用';
COMMENT ON INDEX idx_probe_task_recent IS '按创建时间和 UUID 倒序读取最近批次，保证排序稳定并限制列表查询范围';
