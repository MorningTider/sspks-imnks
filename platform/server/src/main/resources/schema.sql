-- 初始普通 SPK 记录表；后续结构变化须使用版本化迁移。
CREATE TABLE IF NOT EXISTS spk_artifacts (
    id VARCHAR(36) PRIMARY KEY,
    package_id VARCHAR(128) NOT NULL,
    version VARCHAR(255) NOT NULL,
    arch VARCHAR(255) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    state VARCHAR(32) NOT NULL,
    created_at VARCHAR(40) NOT NULL,
    UNIQUE(package_id, version, arch)
);

CREATE TABLE IF NOT EXISTS spk_publication_events (
    id VARCHAR(36) PRIMARY KEY,
    artifact_id VARCHAR(36) NOT NULL,
    previous_state VARCHAR(32) NOT NULL,
    new_state VARCHAR(32) NOT NULL,
    actor VARCHAR(255) NOT NULL,
    occurred_at VARCHAR(40) NOT NULL
);

CREATE TABLE IF NOT EXISTS upstream_projects (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    repository VARCHAR(255) NOT NULL,
    source VARCHAR(16) NOT NULL,
    ref_name VARCHAR(255) NOT NULL,
    fallback_branch VARCHAR(255) NOT NULL
);

CREATE TABLE IF NOT EXISTS upstream_observations (
    id VARCHAR(36) PRIMARY KEY,
    configuration VARCHAR(1024) NOT NULL,
    source VARCHAR(16) NOT NULL,
    ref_name VARCHAR(255) NOT NULL,
    commit_sha VARCHAR(64) NOT NULL,
    checked_at VARCHAR(40) NOT NULL
);

CREATE TABLE IF NOT EXISTS upstream_check_failures (
    id VARCHAR(36) PRIMARY KEY,
    project_id VARCHAR(36) NOT NULL,
    error_code VARCHAR(16) NOT NULL,
    message VARCHAR(255) NOT NULL,
    occurred_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS upstream_imports (
    id VARCHAR(36) PRIMARY KEY,
    project_id VARCHAR(36) NOT NULL,
    artifact_id VARCHAR(36) NOT NULL,
    release_tag VARCHAR(255) NOT NULL,
    commit_sha VARCHAR(64) NOT NULL,
    asset_name VARCHAR(255) NOT NULL,
    download_url VARCHAR(2048) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    imported_at VARCHAR(40) NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_tasks (
    id VARCHAR(36) PRIMARY KEY,
    project_id VARCHAR(36) NOT NULL,
    repository VARCHAR(255) NOT NULL,
    source VARCHAR(16) NOT NULL,
    ref_name VARCHAR(255) NOT NULL,
    commit_sha VARCHAR(40) NOT NULL,
    image VARCHAR(512) NOT NULL,
    state VARCHAR(32) NOT NULL,
    queued_at VARCHAR(40) NOT NULL,
    lease_id VARCHAR(36),
    lease_until BIGINT,
    artifact_id VARCHAR(36)
);

CREATE TABLE IF NOT EXISTS spk_admin_accounts (
    username VARCHAR(255) PRIMARY KEY,
    password_hash VARCHAR(255) NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_ai_providers (
    name VARCHAR(80) PRIMARY KEY,
    base_url VARCHAR(512) NOT NULL,
    model VARCHAR(160) NOT NULL,
    timeout_seconds INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    encrypted_key VARCHAR(4096)
);

CREATE TABLE IF NOT EXISTS spk_admin_setup (
    id INTEGER PRIMARY KEY
);

CREATE TABLE IF NOT EXISTS spk_account_roles (
    username VARCHAR(255) PRIMARY KEY,
    account_role VARCHAR(16) NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_account_audit (
    id VARCHAR(36) PRIMARY KEY,
    username VARCHAR(255),
    action VARCHAR(24) NOT NULL,
    occurred_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_external_imports (
    id VARCHAR(36) PRIMARY KEY,
    artifact_id VARCHAR(36) NOT NULL,
    source_url VARCHAR(2048) NOT NULL,
    md5 VARCHAR(32) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    imported_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_downloads (
    artifact_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    requested_at BIGINT NOT NULL,
    PRIMARY KEY (artifact_id, id)
);

CREATE TABLE IF NOT EXISTS upstream_schedules (
    project_id VARCHAR(36) PRIMARY KEY,
    interval_minutes INTEGER NOT NULL,
    next_check_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_package_categories (
    package_id VARCHAR(128) PRIMARY KEY,
    category VARCHAR(40) NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_recipe_digests (
    task_id VARCHAR(36) PRIMARY KEY,
    recipe_sha256 VARCHAR(64) NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_failures (
    task_id TEXT PRIMARY KEY,
    lease_id TEXT NOT NULL,
    failure_stage TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_pipeline_revisions (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    template TEXT NOT NULL,
    image TEXT NOT NULL,
    work_directory TEXT NOT NULL,
    artifact_path TEXT NOT NULL,
    package_info TEXT NOT NULL,
    service_script TEXT NOT NULL,
    approved_by TEXT
);

CREATE TABLE IF NOT EXISTS spk_build_task_pipelines (
    task_id TEXT PRIMARY KEY,
    pipeline_revision_id TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_task_package_versions (
    task_id TEXT PRIMARY KEY,
    package_version TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_pipeline_upgrade_hooks (
    revision_id TEXT PRIMARY KEY,
    pre_upgrade TEXT,
    post_upgrade TEXT
);

CREATE TABLE IF NOT EXISTS upstream_git_credentials (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL UNIQUE,
    origin VARCHAR(255) NOT NULL,
    username VARCHAR(255) NOT NULL,
    encrypted_secret TEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE CHECK (enabled IN (0, 1))
);

CREATE TABLE IF NOT EXISTS upstream_project_credentials (
    project_id VARCHAR(36) PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    credential_id VARCHAR(36) NOT NULL REFERENCES upstream_git_credentials(id)
);

CREATE TABLE IF NOT EXISTS spk_manual_uploads (
    artifact_id VARCHAR(36) PRIMARY KEY
);

CREATE TABLE IF NOT EXISTS spk_build_task_git_sources (
    task_id VARCHAR(36) PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    credential_id VARCHAR(36) REFERENCES upstream_git_credentials(id)
);

CREATE TABLE IF NOT EXISTS spk_external_sources (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    url VARCHAR(2048) NOT NULL,
    firmware VARCHAR(32) NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_external_source_tokens (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    source_url TEXT NOT NULL,
    ciphertext TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_external_source_matrices (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    targets_json TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_external_source_sync (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    interval_minutes INTEGER NOT NULL,
    next_check INTEGER NOT NULL,
    claim_id TEXT,
    checked_at INTEGER,
    outcome TEXT,
    error_code TEXT,
    variant_count INTEGER NOT NULL DEFAULT 0,
    removed_count INTEGER NOT NULL DEFAULT 0,
    fingerprints TEXT
);

CREATE TABLE IF NOT EXISTS spk_external_source_draft_rules (
    id TEXT PRIMARY KEY,
    source_id TEXT NOT NULL REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    source_url TEXT NOT NULL,
    package_id TEXT NOT NULL,
    arch TEXT NOT NULL,
    use_download_token BOOLEAN NOT NULL,
    last_version TEXT,
    last_md5 TEXT,
    UNIQUE (source_id, package_id, arch)
);

CREATE TABLE IF NOT EXISTS spk_runtime_checks (
    id TEXT PRIMARY KEY,
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id),
    sha256 TEXT NOT NULL,
    firmware TEXT NOT NULL,
    result TEXT NOT NULL,
    notes TEXT NOT NULL,
    actor TEXT NOT NULL,
    checked_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS spk_runtime_checks_artifact
    ON spk_runtime_checks (artifact_id, checked_at DESC);

CREATE TABLE IF NOT EXISTS spk_external_source_release_rules (
    rule_id TEXT PRIMARY KEY REFERENCES spk_external_source_draft_rules(id) ON DELETE CASCADE,
    firmware TEXT NOT NULL,
    artifact_id TEXT REFERENCES spk_artifacts(id)
);

CREATE TABLE IF NOT EXISTS spk_platform_events (
    id TEXT PRIMARY KEY,
    category TEXT NOT NULL,
    subject_id TEXT NOT NULL,
    outcome TEXT NOT NULL,
    error_code TEXT,
    occurred_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS spk_platform_events_recent ON spk_platform_events(occurred_at DESC);

CREATE TABLE IF NOT EXISTS spk_platform_event_reads (
    username TEXT NOT NULL,
    category TEXT NOT NULL,
    event_id TEXT NOT NULL,
    PRIMARY KEY (username, category, event_id)
);

CREATE TABLE IF NOT EXISTS spk_webhook_deliveries (
    event_id TEXT PRIMARY KEY,
    destination_hash TEXT NOT NULL,
    category TEXT NOT NULL,
    payload TEXT NOT NULL,
    state TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt INTEGER NOT NULL,
    claim_id TEXT,
    last_status INTEGER
);
CREATE INDEX IF NOT EXISTS spk_webhook_deliveries_due
    ON spk_webhook_deliveries(destination_hash, state, next_attempt);

CREATE TABLE IF NOT EXISTS spk_webhook_channels (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    url TEXT NOT NULL,
    categories TEXT NOT NULL,
    enabled INTEGER NOT NULL,
    encrypted_token TEXT
);

CREATE TABLE IF NOT EXISTS spk_build_attempt_phases (
    attempt_id TEXT NOT NULL,
    task_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    stage TEXT NOT NULL,
    elapsed_millis INTEGER NOT NULL,
    finished_at TEXT NOT NULL,
    PRIMARY KEY (attempt_id, position)
);
CREATE INDEX IF NOT EXISTS spk_build_attempt_phases_task
    ON spk_build_attempt_phases(task_id, finished_at DESC, attempt_id, position);

CREATE TABLE IF NOT EXISTS spk_build_heartbeats (
    task_id TEXT PRIMARY KEY,
    lease_id TEXT NOT NULL,
    hard_until INTEGER NOT NULL,
    heartbeat_at INTEGER
);

CREATE TABLE IF NOT EXISTS spk_build_image_evidence (
    task_id TEXT NOT NULL,
    lease_id TEXT NOT NULL,
    image_id TEXT NOT NULL,
    image_platform TEXT,
    PRIMARY KEY (task_id, lease_id)
);

CREATE TABLE IF NOT EXISTS spk_build_automation (
    project_id TEXT PRIMARY KEY,
    pipeline_revision_id TEXT NOT NULL,
    version_base TEXT NOT NULL,
    next_revision INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_build_automation_runs (
    project_id TEXT NOT NULL,
    pipeline_revision_id TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    task_id TEXT NOT NULL,
    PRIMARY KEY (project_id, pipeline_revision_id, commit_sha)
);

CREATE TABLE IF NOT EXISTS spk_build_automation_release (
    project_id TEXT PRIMARY KEY,
    firmware TEXT NOT NULL
);
