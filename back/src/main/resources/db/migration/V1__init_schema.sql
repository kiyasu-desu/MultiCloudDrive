-- 1. 异构存储源配置与状态表
CREATE TABLE storage_source (
    id               BIGSERIAL    PRIMARY KEY,
    name             VARCHAR(64)  NOT NULL UNIQUE,
    source_type      VARCHAR(32)  NOT NULL CHECK (source_type IN ('LOCAL', 'S3', 'WEBDAV')),
    base_path        VARCHAR(512) NOT NULL DEFAULT '/',
    encrypted_config TEXT         NOT NULL,
    total_bytes      BIGINT       NOT NULL DEFAULT 0 CHECK (total_bytes >= 0),
    used_bytes       BIGINT       NOT NULL DEFAULT 0 CHECK (used_bytes >= 0),
    priority_weight  INT          NOT NULL DEFAULT 50 CHECK (priority_weight BETWEEN 1 AND 100),
    health_status    VARCHAR(24)  NOT NULL DEFAULT 'UNVERIFIED'
                     CHECK (health_status IN ('UNVERIFIED', 'ONLINE', 'DEGRADED', 'OFFLINE', 'DISABLED')),
    last_latency_ms  INT          CHECK (last_latency_ms >= 0),
    last_probed_at   TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_source_health ON storage_source (health_status);
COMMENT ON TABLE storage_source IS '异构存储源配置与状态表';
COMMENT ON COLUMN storage_source.encrypted_config IS 'AES-256-GCM 密文存储的端点与鉴权凭证';

-- 2. 物理文件对象元数据表
CREATE TABLE file_object (
    id                BIGSERIAL     PRIMARY KEY,
    storage_source_id BIGINT        NOT NULL REFERENCES storage_source(id) ON DELETE RESTRICT,
    object_key        VARCHAR(1024) NOT NULL,
    file_size         BIGINT        NOT NULL DEFAULT 0 CHECK (file_size >= 0),
    quick_hash        VARCHAR(64),
    sha256            VARCHAR(64),
    mime_type         VARCHAR(128)  NOT NULL DEFAULT 'application/octet-stream',
    ref_count         INT           NOT NULL DEFAULT 1 CHECK (ref_count >= 0),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_file_source_key UNIQUE (storage_source_id, object_key)
);
CREATE INDEX idx_file_size ON file_object (file_size);
CREATE INDEX idx_file_size_quick_hash ON file_object (file_size, quick_hash) WHERE quick_hash IS NOT NULL;
CREATE INDEX idx_file_sha256 ON file_object (sha256) WHERE sha256 IS NOT NULL;
COMMENT ON TABLE file_object IS '物理文件实体对象表，支撑漏斗哈希复用与引用计数安全删除';

-- 3. 全局逻辑虚拟目录树表
CREATE TABLE virtual_node (
    id                 BIGSERIAL     PRIMARY KEY,
    parent_id          BIGINT        NOT NULL DEFAULT 0 CHECK (parent_id >= 0),
    node_type          VARCHAR(16)   NOT NULL CHECK (node_type IN ('DIR', 'FILE')),
    name               VARCHAR(255)  NOT NULL,
    logical_path       VARCHAR(2048) NOT NULL,
    file_object_id     BIGINT        REFERENCES file_object(id) ON DELETE RESTRICT,
    status             VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RECYCLED', 'PURGED')),
    original_parent_id BIGINT,
    deleted_at         TIMESTAMPTZ,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_vnode_file_object CHECK (
        (node_type = 'DIR' AND file_object_id IS NULL) OR
        (node_type = 'FILE' AND status <> 'PURGED' AND file_object_id IS NOT NULL) OR
        (node_type = 'FILE' AND status = 'PURGED' AND file_object_id IS NULL)
    )
);
CREATE UNIQUE INDEX uk_vnode_active_parent_name
    ON virtual_node (parent_id, name)
    WHERE status = 'ACTIVE';
CREATE INDEX idx_vnode_parent_status ON virtual_node (parent_id, status);
CREATE INDEX idx_vnode_path ON virtual_node (logical_path text_pattern_ops);
CREATE INDEX idx_vnode_file_object ON virtual_node (file_object_id) WHERE file_object_id IS NOT NULL;
COMMENT ON TABLE virtual_node IS '全局逻辑虚拟目录树，parent_id=0 表示根目录，与物理存储彻底解耦';

-- 4. 操作快照事务表
CREATE TABLE operation_snapshot (
    id             BIGSERIAL   PRIMARY KEY,
    batch_id       VARCHAR(64) NOT NULL,
    op_type        VARCHAR(32) NOT NULL CHECK (op_type IN ('MOVE', 'RENAME', 'SOFT_DELETE', 'RESTORE', 'DEDUP_CLEAN')),
    target_node_id BIGINT      NOT NULL REFERENCES virtual_node(id) ON DELETE CASCADE,
    before_state   JSONB       NOT NULL,
    after_state    JSONB       NOT NULL,
    status         VARCHAR(24) NOT NULL DEFAULT 'COMMITTED' CHECK (status IN ('COMMITTED', 'ROLLED_BACK')),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    rolled_back_at TIMESTAMPTZ
);
CREATE INDEX idx_snapshot_batch ON operation_snapshot (batch_id);
CREATE INDEX idx_snapshot_node ON operation_snapshot (target_node_id);
CREATE INDEX idx_snapshot_time ON operation_snapshot (created_at DESC);
COMMENT ON TABLE operation_snapshot IS '目录变更与去重清理操作快照表，支撑一键事务回滚';

-- 5. 查重扫描任务表
CREATE TABLE dedup_task (
    id                BIGSERIAL   PRIMARY KEY,
    scope_source_id   BIGINT      REFERENCES storage_source(id) ON DELETE SET NULL,
    status            VARCHAR(24) NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    scanned_files     INT         NOT NULL DEFAULT 0 CHECK (scanned_files >= 0),
    l1_candidates     INT         NOT NULL DEFAULT 0 CHECK (l1_candidates >= 0),
    l2_candidates     INT         NOT NULL DEFAULT 0 CHECK (l2_candidates >= 0),
    duplicate_groups  INT         NOT NULL DEFAULT 0 CHECK (duplicate_groups >= 0),
    reclaimable_bytes BIGINT      NOT NULL DEFAULT 0 CHECK (reclaimable_bytes >= 0),
    error_message     TEXT,
    started_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at       TIMESTAMPTZ
);
CREATE INDEX idx_dedup_task_time ON dedup_task (started_at DESC);
COMMENT ON TABLE dedup_task IS '跨源三级漏斗查重任务执行记录表';

-- 6. 重复文件冗余簇表
CREATE TABLE dedup_group (
    id                BIGSERIAL    PRIMARY KEY,
    task_id           BIGINT       NOT NULL REFERENCES dedup_task(id) ON DELETE CASCADE,
    match_type        VARCHAR(32)  NOT NULL DEFAULT 'EXACT_SHA256'
                      CHECK (match_type IN ('EXACT_SHA256', 'SIMHASH', 'PHASH')),
    fingerprint       VARCHAR(128) NOT NULL,
    file_size         BIGINT       NOT NULL DEFAULT 0,
    file_count        INT          NOT NULL DEFAULT 2 CHECK (file_count >= 2),
    reclaimable_bytes BIGINT       NOT NULL DEFAULT 0
);
CREATE INDEX idx_dedup_group_task ON dedup_group (task_id);
COMMENT ON TABLE dedup_group IS '重复文件冗余簇表，预留 SIMHASH 与 PHASH 近似匹配维度';

-- 7. 冗余簇成员明细表
CREATE TABLE dedup_group_item (
    id              BIGSERIAL   PRIMARY KEY,
    group_id        BIGINT      NOT NULL REFERENCES dedup_group(id) ON DELETE CASCADE,
    virtual_node_id BIGINT      NOT NULL REFERENCES virtual_node(id) ON DELETE CASCADE,
    is_recommended  BOOLEAN     NOT NULL DEFAULT FALSE,
    action_status   VARCHAR(24) NOT NULL DEFAULT 'PENDING' CHECK (action_status IN ('PENDING', 'KEPT', 'CLEANED')),
    CONSTRAINT uk_dedup_item_group_node UNIQUE (group_id, virtual_node_id)
);
CREATE INDEX idx_dedup_item_group ON dedup_group_item (group_id);
CREATE INDEX idx_dedup_item_node ON dedup_group_item (virtual_node_id);
COMMENT ON TABLE dedup_group_item IS '冗余簇关联虚拟文件成员明细表';

-- 8. 存储源健康与容量采样日志表
CREATE TABLE storage_health_log (
    id                BIGSERIAL   PRIMARY KEY,
    storage_source_id BIGINT      NOT NULL REFERENCES storage_source(id) ON DELETE CASCADE,
    probe_status      VARCHAR(24) NOT NULL CHECK (probe_status IN ('ONLINE', 'DEGRADED', 'OFFLINE')),
    latency_ms        INT         NOT NULL DEFAULT 0 CHECK (latency_ms >= 0),
    used_bytes        BIGINT      NOT NULL DEFAULT 0 CHECK (used_bytes >= 0),
    sampled_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_health_log_source_time ON storage_health_log (storage_source_id, sampled_at DESC);
COMMENT ON TABLE storage_health_log IS '存储源周期性探活延迟与已用空间采样历史表';
