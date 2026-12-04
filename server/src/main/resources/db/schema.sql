-- SPK 平台的 SQLite 表结构。

-- 套件安装包、版本、架构、摘要及发布状态。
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
    manual_upload INTEGER NOT NULL DEFAULT 0 CHECK (manual_upload IN (0, 1)),
    maintainer TEXT,
    description TEXT,
    minimum_dsm TEXT,
    maximum_dsm TEXT,
    models TEXT,
    excluded_models TEXT,
    excluded_architectures TEXT,
    UNIQUE(package_id, version, arch)
);

-- 套件源版本回退后暂停该套件的自动公开发布。
CREATE TABLE IF NOT EXISTS spk_automatic_publication_holds (
    package_id TEXT PRIMARY KEY,
    held_by TEXT NOT NULL,
    held_at TEXT NOT NULL
);

-- 上游项目及版本来源配置。
CREATE TABLE IF NOT EXISTS upstream_projects (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    repository VARCHAR(255) NOT NULL,
    source VARCHAR(16) NOT NULL,
    ref_name VARCHAR(255) NOT NULL,
    fallback_branch VARCHAR(255) NOT NULL,
    deployment_policy TEXT NOT NULL DEFAULT 'NATIVE_PREFERRED' CHECK (deployment_policy IN ('NATIVE_PREFERRED', 'NATIVE_ONLY', 'CONTAINER_ALLOWED')),
    include_prereleases INTEGER NOT NULL DEFAULT 0 CHECK (include_prereleases IN (0, 1)),
    release_asset_suffix TEXT
);

-- 上游项目最近一次成功检测的候选。
CREATE TABLE IF NOT EXISTS upstream_observations (
    id VARCHAR(36) PRIMARY KEY,
    configuration VARCHAR(1024) NOT NULL,
    source VARCHAR(16) NOT NULL,
    ref_name VARCHAR(255) NOT NULL,
    commit_sha VARCHAR(64) NOT NULL,
    checked_at VARCHAR(40) NOT NULL
);

-- 保存最近一次上游候选的发行附件及上游版本标记。
CREATE TABLE IF NOT EXISTS upstream_observation_assets (
    project_id TEXT PRIMARY KEY,
    assets_json TEXT NOT NULL
);

-- 上游版本检测失败历史。
CREATE TABLE IF NOT EXISTS upstream_check_failures (
    id VARCHAR(36) PRIMARY KEY,
    project_id VARCHAR(36) NOT NULL,
    error_code VARCHAR(16) NOT NULL,
    message VARCHAR(255) NOT NULL,
    occurred_at BIGINT NOT NULL
);

-- 上游发行附件的套件导入来源及摘要。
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

-- 构建任务、固定输入、租约及产物关联。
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
    artifact_id VARCHAR(36),
    pipeline_revision_id TEXT REFERENCES spk_build_pipeline_revisions(id),
    package_version TEXT,
    recipe_sha256 TEXT,
    automatic_task INTEGER NOT NULL DEFAULT 0 CHECK (automatic_task IN (0, 1)),
    https_git_required INTEGER NOT NULL DEFAULT 0 CHECK (https_git_required IN (0, 1)),
    git_credential_id TEXT REFERENCES upstream_git_credentials(id)
);

-- 平台账号及密码哈希。
CREATE TABLE IF NOT EXISTS spk_admin_accounts (
    username VARCHAR(255) PRIMARY KEY,
    password_hash VARCHAR(255) NOT NULL
);

-- AI 服务配置及加密凭证。
CREATE TABLE IF NOT EXISTS spk_ai_providers (
    name VARCHAR(80) PRIMARY KEY,
    base_url VARCHAR(512) NOT NULL,
    model VARCHAR(160) NOT NULL,
    timeout_seconds INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    encrypted_key VARCHAR(4096)
);

-- 候选配方的 AI 调用结果、耗时和服务返回的令牌用量。
CREATE TABLE IF NOT EXISTS spk_ai_recipe_calls (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    provider TEXT NOT NULL,
    model TEXT NOT NULL,
    started_at INTEGER NOT NULL,
    elapsed_millis INTEGER NOT NULL,
    status TEXT NOT NULL,
    error_code TEXT,
    prompt_tokens INTEGER,
    completion_tokens INTEGER
);

-- 按项目保存候选配方服务顺序、每日调用预算和单次输出上限。
CREATE TABLE IF NOT EXISTS spk_ai_recipe_policies (
    project_id TEXT PRIMARY KEY,
    provider_order TEXT NOT NULL,
    daily_calls INTEGER NOT NULL,
    max_output_tokens INTEGER NOT NULL
);

-- 失败构建的候选修复、原流水线修订、建议差异和结束状态。
CREATE TABLE IF NOT EXISTS spk_ai_recipe_repairs (
    id TEXT PRIMARY KEY,
    task_id TEXT NOT NULL,
    revision_id TEXT NOT NULL,
    started_at INTEGER NOT NULL,
    status TEXT NOT NULL,
    changes TEXT
);

-- 首个管理员注册占用标记。
CREATE TABLE IF NOT EXISTS spk_admin_setup (
    id INTEGER PRIMARY KEY
);

-- 账号与平台角色的关联。
CREATE TABLE IF NOT EXISTS spk_account_roles (
    username VARCHAR(255) PRIMARY KEY,
    account_role VARCHAR(16) NOT NULL
);

-- 账号登录及密码修改的审计记录。
CREATE TABLE IF NOT EXISTS spk_account_audit (
    id VARCHAR(36) PRIMARY KEY,
    username VARCHAR(255),
    action VARCHAR(24) NOT NULL,
    occurred_at BIGINT NOT NULL
);

-- 第三方套件入库的来源与校验摘要。
CREATE TABLE IF NOT EXISTS spk_external_imports (
    id VARCHAR(36) PRIMARY KEY,
    artifact_id VARCHAR(36) NOT NULL,
    source_url VARCHAR(2048) NOT NULL,
    md5 VARCHAR(32) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    imported_at BIGINT NOT NULL
);

-- 套件下载请求计数。
CREATE TABLE IF NOT EXISTS spk_downloads (
    artifact_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    requested_at BIGINT NOT NULL,
    PRIMARY KEY (artifact_id, id)
);

-- 上游项目检测间隔与下次执行时间。
CREATE TABLE IF NOT EXISTS upstream_schedules (
    project_id VARCHAR(36) PRIMARY KEY,
    interval_minutes INTEGER NOT NULL,
    next_check_at BIGINT NOT NULL
);

-- 按套件标识保存的分类。
CREATE TABLE IF NOT EXISTS spk_package_categories (
    package_id VARCHAR(128) PRIMARY KEY,
    category VARCHAR(40) NOT NULL
);

-- 构建任务失败阶段及故障分类。
CREATE TABLE IF NOT EXISTS spk_build_failures (
    task_id TEXT PRIMARY KEY,
    lease_id TEXT NOT NULL,
    failure_stage TEXT NOT NULL
);

-- 项目流水线修订及审批记录。
CREATE TABLE IF NOT EXISTS spk_build_pipeline_revisions (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    template TEXT NOT NULL,
    image TEXT NOT NULL,
    work_directory TEXT NOT NULL,
    artifact_path TEXT NOT NULL,
    package_info TEXT NOT NULL,
    service_script TEXT NOT NULL,
    approved_by TEXT,
    schema_version INTEGER NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    pre_upgrade TEXT,
    post_upgrade TEXT,
    package_step TEXT
);

-- 按 HTTPS 来源绑定的加密 Git 凭证。
CREATE TABLE IF NOT EXISTS upstream_git_credentials (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL UNIQUE,
    origin VARCHAR(255) NOT NULL,
    username VARCHAR(255) NOT NULL,
    encrypted_secret TEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE CHECK (enabled IN (0, 1))
);

-- 上游项目与 Git 凭证的关联。
CREATE TABLE IF NOT EXISTS upstream_project_credentials (
    project_id VARCHAR(36) PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    credential_id VARCHAR(36) NOT NULL REFERENCES upstream_git_credentials(id)
);

-- 已保存的第三方 DSM 套件源配置。
CREATE TABLE IF NOT EXISTS spk_external_sources (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    url VARCHAR(2048) NOT NULL,
    firmware VARCHAR(32) NOT NULL
);

-- 第三方套件源的加密目录令牌。
CREATE TABLE IF NOT EXISTS spk_external_source_tokens (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    source_url TEXT NOT NULL,
    ciphertext TEXT NOT NULL
);

-- 第三方套件源的 DSM 查询目标矩阵。
CREATE TABLE IF NOT EXISTS spk_external_source_matrices (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    targets_json TEXT NOT NULL
);

-- 第三方套件源定时发现计划与运行状态。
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

-- 第三方套件自动导入待审草稿的规则及处理状态。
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

-- 按安装包摘要记录的 DSM 实机测试结果。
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

-- 第三方套件同步后的自动发布门槛。
CREATE TABLE IF NOT EXISTS spk_external_source_release_rules (
    rule_id TEXT PRIMARY KEY REFERENCES spk_external_source_draft_rules(id) ON DELETE CASCADE,
    firmware TEXT NOT NULL,
    artifact_id TEXT REFERENCES spk_artifacts(id)
);

-- 上游检测、套件发布及同步等平台事件。
CREATE TABLE IF NOT EXISTS spk_platform_events (
    id TEXT PRIMARY KEY,
    category TEXT NOT NULL,
    subject_id TEXT NOT NULL,
    outcome TEXT NOT NULL,
    error_code TEXT,
    occurred_at INTEGER NOT NULL
);

-- 按账号保存的平台事件已读状态。
CREATE TABLE IF NOT EXISTS spk_platform_event_reads (
    username TEXT NOT NULL,
    category TEXT NOT NULL,
    event_id TEXT NOT NULL,
    PRIMARY KEY (username, category, event_id)
);

-- 平台事件 Webhook 投递、重试及结果记录。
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

-- Webhook 通道、订阅及加密凭证。
CREATE TABLE IF NOT EXISTS spk_webhook_channels (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    url TEXT NOT NULL,
    categories TEXT NOT NULL,
    enabled INTEGER NOT NULL,
    encrypted_token TEXT
);

-- 构建任务各次租约的阶段状态及耗时。
CREATE TABLE IF NOT EXISTS spk_build_attempt_phases (
    attempt_id TEXT NOT NULL,
    task_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    stage TEXT NOT NULL,
    elapsed_millis INTEGER NOT NULL,
    finished_at TEXT NOT NULL,
    PRIMARY KEY (attempt_id, position)
);

-- 构建 Worker 的心跳及租约续期状态。
CREATE TABLE IF NOT EXISTS spk_build_heartbeats (
    task_id TEXT PRIMARY KEY,
    lease_id TEXT NOT NULL,
    hard_until INTEGER NOT NULL,
    heartbeat_at INTEGER
);

-- 构建实际使用的容器镜像及目标平台。
CREATE TABLE IF NOT EXISTS spk_build_image_evidence (
    task_id TEXT NOT NULL,
    lease_id TEXT NOT NULL,
    image_id TEXT NOT NULL,
    image_platform TEXT,
    PRIMARY KEY (task_id, lease_id)
);

-- 项目自动构建策略及下一 SPK 修订号。
CREATE TABLE IF NOT EXISTS spk_build_automation (
    project_id TEXT PRIMARY KEY,
    pipeline_revision_id TEXT NOT NULL,
    version_base TEXT NOT NULL,
    next_revision INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    keep_latest INTEGER CHECK (keep_latest IN (0, 1)),
    publish_firmware TEXT
);

-- 首次仅观察模式下记录的基准提交。
CREATE TABLE IF NOT EXISTS spk_build_automation_baseline (
    project_id TEXT PRIMARY KEY,
    commit_sha TEXT NOT NULL
);

-- 自动构建提交与入队任务的对应关系。
CREATE TABLE IF NOT EXISTS spk_build_automation_runs (
    project_id TEXT NOT NULL,
    pipeline_revision_id TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    task_id TEXT NOT NULL,
    PRIMARY KEY (project_id, pipeline_revision_id, commit_sha)
);

-- 构建任务最近十次尝试的构建输出。
CREATE TABLE IF NOT EXISTS spk_build_attempt_logs (
    task_id TEXT NOT NULL,
    attempt_id TEXT NOT NULL,
    output TEXT NOT NULL,
    PRIMARY KEY (task_id, attempt_id)
);

-- 套件发布状态变更及操作审计。
CREATE TABLE IF NOT EXISTS spk_publication_events (
    id VARCHAR(36) PRIMARY KEY,
    artifact_id VARCHAR(36) NOT NULL REFERENCES spk_artifacts(id),
    previous_state VARCHAR(32) NOT NULL,
    new_state VARCHAR(32) NOT NULL,
    actor VARCHAR(255) NOT NULL,
    occurred_at VARCHAR(40) NOT NULL
);

-- 构建步骤的执行器、前序产物引用、归档路径及执行顺序。
CREATE TABLE IF NOT EXISTS spk_build_pipeline_stages (
    revision_id TEXT NOT NULL REFERENCES spk_build_pipeline_revisions(id),
    position INTEGER NOT NULL,
    name TEXT NOT NULL,
    image TEXT NOT NULL,
    work_directory TEXT NOT NULL,
    command TEXT NOT NULL,
    artifact_path TEXT NOT NULL,
    executor TEXT NOT NULL DEFAULT 'shell' CHECK (executor IN ('shell', 'python', 'python-script', 'maven', 'npm', 'pnpm', 'compose')),
    step_key TEXT,
    input_steps TEXT NOT NULL DEFAULT '[]',
    PRIMARY KEY (revision_id, position),
    UNIQUE (revision_id, step_key)
);

-- 调度领取、版本追溯、套件目录及审计的查询索引。
CREATE INDEX IF NOT EXISTS idx_spk_ai_recipe_calls_project ON spk_ai_recipe_calls(project_id, started_at);
CREATE INDEX IF NOT EXISTS idx_spk_ai_recipe_repairs_task ON spk_ai_recipe_repairs(task_id);
CREATE INDEX IF NOT EXISTS spk_runtime_checks_artifact
    ON spk_runtime_checks (artifact_id, checked_at DESC);
CREATE INDEX IF NOT EXISTS spk_platform_events_recent ON spk_platform_events(occurred_at DESC);
CREATE INDEX IF NOT EXISTS spk_webhook_deliveries_due
    ON spk_webhook_deliveries(destination_hash, state, next_attempt);
CREATE INDEX IF NOT EXISTS spk_build_attempt_phases_task
    ON spk_build_attempt_phases(task_id, finished_at DESC, attempt_id, position);
CREATE INDEX IF NOT EXISTS idx_build_tasks_queue ON spk_build_tasks(state, queued_at, id);
CREATE INDEX IF NOT EXISTS idx_build_tasks_lease ON spk_build_tasks(state, lease_until);
CREATE INDEX IF NOT EXISTS idx_build_tasks_artifact ON spk_build_tasks(artifact_id);
CREATE INDEX IF NOT EXISTS idx_publication_artifact ON spk_publication_events(artifact_id, new_state, occurred_at);
CREATE INDEX IF NOT EXISTS idx_upstream_import_artifact ON upstream_imports(artifact_id);
CREATE INDEX IF NOT EXISTS idx_external_import_artifact ON spk_external_imports(artifact_id);
CREATE INDEX IF NOT EXISTS idx_artifacts_created ON spk_artifacts(created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_artifacts_state_created ON spk_artifacts(state, created_at DESC, id DESC);
