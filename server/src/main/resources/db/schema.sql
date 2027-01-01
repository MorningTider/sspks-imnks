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

-- 手动删除最后一个已发布过的版本后，自动发布仍需避免降级。
CREATE TABLE IF NOT EXISTS spk_deleted_publication_highs (
    package_id TEXT NOT NULL,
    arch TEXT NOT NULL,
    version TEXT NOT NULL,
    PRIMARY KEY (package_id, arch)
);

-- 套件源版本回退后暂停该套件的自动公开发布。
CREATE TABLE IF NOT EXISTS spk_automatic_publication_holds (
    package_id TEXT PRIMARY KEY,
    held_by TEXT NOT NULL,
    held_at TEXT NOT NULL
);

-- 单个套件在 DS920+ 验收地址上提供的版本。
CREATE TABLE IF NOT EXISTS spk_dsm_acceptance_sources (
    package_id TEXT PRIMARY KEY,
    token_hash TEXT NOT NULL UNIQUE,
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    expires_at INTEGER NOT NULL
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
    release_asset_suffix TEXT,
    package_developer TEXT,
    package_developer_url TEXT,
    package_publisher TEXT,
    package_icon_path TEXT,
    package_icon_upload TEXT
);

CREATE TABLE IF NOT EXISTS spk_upstream_resource_revisions (
    id TEXT PRIMARY KEY,
    resource_id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision >= 1),
    name TEXT NOT NULL,
    type TEXT NOT NULL,
    location_json TEXT NOT NULL,
    archived INTEGER NOT NULL CHECK (archived IN (0, 1)),
    updated_at INTEGER NOT NULL,
    UNIQUE (resource_id, revision)
);

-- 每次启用或更换来源开始新的跟踪序列。检查状态与不可变的取件参数分开。
CREATE TABLE IF NOT EXISTS spk_upstream_resource_checks (
    revision_id TEXT PRIMARY KEY REFERENCES spk_upstream_resource_revisions(id) ON DELETE CASCADE,
    series_id TEXT NOT NULL,
    checked_at INTEGER NOT NULL,
    error TEXT
);
CREATE INDEX IF NOT EXISTS idx_resource_check_series ON spk_upstream_resource_checks(series_id);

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

-- 固定上游提交的最新分析报告和最近一次分析结果。
CREATE TABLE IF NOT EXISTS upstream_analysis_reports (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    repository TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    credential_id TEXT,
    report_json TEXT,
    analyzed_at TEXT,
    attempted_at INTEGER NOT NULL,
    error_code TEXT,
    error_message TEXT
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

-- 上游项目的可视化更新流水线。
CREATE TABLE IF NOT EXISTS upstream_workflows (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    scheduled INTEGER NOT NULL CHECK (scheduled IN (0, 1)),
    revision TEXT NOT NULL,
    steps_json TEXT NOT NULL
);

-- 工具链迁移只关联语义等价的修订，正常编辑产生的修订重新按输入去重。
CREATE TABLE IF NOT EXISTS upstream_workflow_toolchain_migrations (
    project_id TEXT NOT NULL REFERENCES upstream_workflows(project_id) ON DELETE CASCADE,
    revision TEXT NOT NULL,
    previous_revision TEXT NOT NULL,
    from_recipe TEXT NOT NULL,
    to_recipe TEXT NOT NULL,
    actor TEXT NOT NULL,
    changed_at BIGINT NOT NULL,
    PRIMARY KEY (project_id, revision)
);

CREATE TABLE IF NOT EXISTS upstream_workflow_creators (
    project_id TEXT PRIMARY KEY REFERENCES upstream_workflows(project_id) ON DELETE CASCADE,
    username TEXT NOT NULL
);

-- 流水线节点的日历规则独立于旧版间隔配置。
CREATE TABLE IF NOT EXISTS upstream_workflow_schedules (
    project_id TEXT PRIMARY KEY REFERENCES upstream_workflows(project_id) ON DELETE CASCADE,
    rule_json TEXT NOT NULL,
    next_check_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_upstream_workflow_schedules_due
    ON upstream_workflow_schedules(next_check_at);

-- 仅登记主动选择只跟踪标签名的流水线，旧配置继续检测同名标签内容变化。
CREATE TABLE IF NOT EXISTS upstream_workflow_tag_only (
    project_id TEXT PRIMARY KEY REFERENCES upstream_workflows(project_id) ON DELETE CASCADE
);

-- 每条流水线可有多个触发入口。
CREATE TABLE IF NOT EXISTS upstream_workflow_entries (
    project_id TEXT NOT NULL REFERENCES upstream_workflows(project_id) ON DELETE CASCADE,
    id TEXT NOT NULL,
    rule_json TEXT NOT NULL,
    next_at BIGINT,
    last_checked_at BIGINT,
    PRIMARY KEY (project_id, id)
);
CREATE INDEX IF NOT EXISTS idx_upstream_workflow_entries_due ON upstream_workflow_entries(next_at);

-- 项目外部触发令牌只保存摘要。
CREATE TABLE IF NOT EXISTS upstream_workflow_triggers (
    project_id TEXT PRIMARY KEY REFERENCES upstream_workflows(project_id) ON DELETE CASCADE,
    digest TEXT NOT NULL
);

-- 一次更新流水线的固定输入和执行进度。
CREATE TABLE IF NOT EXISTS upstream_workflow_runs (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    revision TEXT NOT NULL,
    steps_json TEXT NOT NULL,
    candidate_json TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('QUEUED','RUNNING','WAITING','FAILED','SUCCEEDED')),
    next_step INTEGER NOT NULL,
    artifact_id TEXT,
    build_id TEXT,
    message TEXT,
    created_at INTEGER NOT NULL,
    available_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_upstream_workflow_runs_queue
    ON upstream_workflow_runs(state, available_at, created_at);
CREATE INDEX IF NOT EXISTS idx_upstream_workflow_runs_project
    ON upstream_workflow_runs(project_id, created_at DESC);

-- 同一次运行中各节点的进度及输出，和运行队列状态一起提交。
CREATE TABLE IF NOT EXISTS upstream_workflow_runtime (
    run_id TEXT PRIMARY KEY REFERENCES upstream_workflow_runs(id) ON DELETE CASCADE,
    nodes_json TEXT NOT NULL
);

-- 工作台中可拖入任意项目的脚本节点定义。
CREATE TABLE IF NOT EXISTS upstream_workflow_node_templates (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    image TEXT NOT NULL,
    work_directory TEXT NOT NULL,
    command TEXT NOT NULL
);

-- 自定义节点的运行环境，旧节点默认使用 Bash。
CREATE TABLE IF NOT EXISTS upstream_workflow_node_runtimes (
    template_id TEXT PRIMARY KEY REFERENCES upstream_workflow_node_templates(id) ON DELETE CASCADE,
    runtime TEXT NOT NULL CHECK (runtime IN ('shell', 'python', 'npm'))
);

-- 节点模板端口独立存储，已有模板仍可读取。
CREATE TABLE IF NOT EXISTS upstream_workflow_node_contracts (
    template_id TEXT PRIMARY KEY REFERENCES upstream_workflow_node_templates(id) ON DELETE CASCADE,
    contract_json TEXT NOT NULL
);

-- 独立脚本任务以普通 Worker 租约执行，不要求返回 SPK。
CREATE TABLE IF NOT EXISTS spk_build_scripts (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    image TEXT NOT NULL,
    work_directory TEXT NOT NULL,
    command TEXT NOT NULL
);

-- 脚本节点之间交接文件，配置与任务修订一起固定。
CREATE TABLE IF NOT EXISTS spk_build_script_io (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_scripts(task_id) ON DELETE CASCADE,
    produces_file INTEGER NOT NULL CHECK (produces_file IN (0, 1))
);
CREATE TABLE IF NOT EXISTS spk_build_script_inputs (
    task_id TEXT NOT NULL REFERENCES spk_build_script_io(task_id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    source_task_id TEXT NOT NULL,
    PRIMARY KEY (task_id, name)
);
CREATE TABLE IF NOT EXISTS spk_build_script_outputs (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_script_io(task_id) ON DELETE CASCADE,
    content BLOB NOT NULL CHECK (length(content) <= 8388608),
    sha256 TEXT NOT NULL
);

-- 脚本值与任务修订一起固定，输出随成功状态原子提交。
CREATE TABLE IF NOT EXISTS spk_build_script_values (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_scripts(task_id) ON DELETE CASCADE,
    spec_json TEXT NOT NULL,
    outputs_json TEXT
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
    lease_id TEXT,
    lease_until BIGINT,
    artifact_id VARCHAR(36),
    pipeline_revision_id TEXT REFERENCES spk_build_pipeline_revisions(id),
    package_version TEXT,
    recipe_sha256 TEXT,
    automatic_task INTEGER NOT NULL DEFAULT 0 CHECK (automatic_task IN (0, 1)),
    https_git_required INTEGER NOT NULL DEFAULT 0 CHECK (https_git_required IN (0, 1)),
    git_credential_id TEXT REFERENCES upstream_git_credentials(id)
);

-- 提交构建时由维护者确认的应用版本。
CREATE TABLE IF NOT EXISTS spk_build_application_versions (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    application_version TEXT NOT NULL CHECK (length(application_version) BETWEEN 1 AND 128)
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

CREATE TABLE IF NOT EXISTS spk_ai_provider_protocols (
    provider_name VARCHAR(80) PRIMARY KEY REFERENCES spk_ai_providers(name) ON DELETE CASCADE,
    protocol TEXT NOT NULL CHECK (protocol IN ('OPENAI_COMPATIBLE', 'ANTHROPIC_MESSAGES'))
);

CREATE TABLE IF NOT EXISTS spk_ai_provider_models (
    provider_name VARCHAR(80) PRIMARY KEY REFERENCES spk_ai_providers(name) ON DELETE CASCADE,
    model_ids TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_ai_mcp_servers (
    name TEXT PRIMARY KEY,
    endpoint TEXT NOT NULL,
    encrypted_token TEXT,
    allowed_tools TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS spk_mcp_access_tokens (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    project_id TEXT NOT NULL,
    token_digest TEXT NOT NULL UNIQUE,
    trigger_allowed INTEGER NOT NULL CHECK (trigger_allowed IN (0, 1)),
    issued_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    revoked_at INTEGER
);

CREATE TABLE IF NOT EXISTS spk_ai_skills (
    name TEXT PRIMARY KEY,
    instructions TEXT NOT NULL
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

-- AI 修复试构建独立于生产任务与制品库，按不可变修订拦截审批。
CREATE TABLE IF NOT EXISTS spk_build_replays (
    revision_id TEXT PRIMARY KEY REFERENCES spk_build_pipeline_revisions(id) ON DELETE CASCADE,
    repair_id TEXT NOT NULL UNIQUE,
    task_id TEXT NOT NULL UNIQUE,
    requested_by TEXT NOT NULL,
    result_sha256 TEXT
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

-- 对已经入库的成品包补充公开目录署名，不改变文件或验收声明。
CREATE TABLE IF NOT EXISTS spk_catalog_credits (
    artifact_id TEXT PRIMARY KEY REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    developer TEXT NOT NULL,
    developer_url TEXT NOT NULL,
    publisher TEXT NOT NULL
);

-- 本地套件在 DSM 套件中心的原生分类，与网页自定义分类独立。
CREATE TABLE IF NOT EXISTS spk_dsm_categories (
    package_id VARCHAR(128) PRIMARY KEY,
    categories TEXT NOT NULL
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
    package_step TEXT,
    package_icon TEXT,
    package_info_source TEXT
);

CREATE TABLE IF NOT EXISTS spk_build_recipe_versions (
    recipe_key TEXT NOT NULL,
    version INTEGER NOT NULL CHECK (version > 0),
    revision_id TEXT NOT NULL REFERENCES spk_build_pipeline_revisions(id),
    published_by TEXT NOT NULL,
    published_at INTEGER NOT NULL,
    PRIMARY KEY (recipe_key, version),
    UNIQUE (recipe_key, revision_id)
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

-- 项目级 GitHub API 绑定与 Git 拉取凭证隔离，已有项目继承平台策略。
CREATE TABLE IF NOT EXISTS upstream_project_github_api (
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

-- 构建节点镜像缓存任务及最后一次校验结果。
CREATE TABLE IF NOT EXISTS spk_build_image_preparations (
    id TEXT PRIMARY KEY,
    image TEXT NOT NULL UNIQUE,
    state TEXT NOT NULL,
    actual_image_id TEXT,
    failure TEXT,
    updated_at BIGINT NOT NULL,
    lease_id TEXT,
    lease_until BIGINT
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

-- 现有阶段表保留 Bash 执行器，单独记录需要隔离 BuildKit 的阶段。
CREATE TABLE IF NOT EXISTS spk_build_stage_buildkit (
    revision_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    PRIMARY KEY (revision_id, position),
    FOREIGN KEY (revision_id, position) REFERENCES spk_build_pipeline_stages(revision_id, position) ON DELETE CASCADE
);

-- 只有显式固定外部依赖归档的步骤在此保存配置。
CREATE TABLE IF NOT EXISTS spk_build_stage_dependencies (
    revision_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    sha256 TEXT NOT NULL,
    PRIMARY KEY (revision_id, position),
    FOREIGN KEY (revision_id, position) REFERENCES spk_build_pipeline_stages(revision_id, position)
        ON DELETE CASCADE
);

-- 自动构建步骤锁定工具版本，镜像摘要由步骤表保存。
CREATE TABLE IF NOT EXISTS spk_build_stage_toolchains (
    revision_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    template TEXT NOT NULL,
    toolchain_lock TEXT NOT NULL,
    PRIMARY KEY (revision_id, position),
    FOREIGN KEY (revision_id, position) REFERENCES spk_build_pipeline_stages(revision_id, position)
        ON DELETE CASCADE
);

-- 已审批构建步骤声明可从工作流接收的命名归档。
CREATE TABLE IF NOT EXISTS spk_build_stage_archive_inputs (
    revision_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    input_name TEXT NOT NULL,
    PRIMARY KEY (revision_id, position),
    FOREIGN KEY (revision_id, position) REFERENCES spk_build_pipeline_stages(revision_id, position)
        ON DELETE CASCADE
);

-- 仅记录自动生成了更新说明的任务。历史任务和手动模式沿用已审批修订。
CREATE TABLE IF NOT EXISTS spk_build_task_info (
    task_id TEXT PRIMARY KEY NOT NULL REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    package_info TEXT NOT NULL
);

-- 构建重试复用同一份上游附件校验信息。
CREATE TABLE IF NOT EXISTS spk_build_release_assets (
    task_id TEXT NOT NULL REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    size INTEGER NOT NULL,
    digest TEXT NOT NULL,
    PRIMARY KEY (task_id, name)
);

-- 工作流为构建任务固定本次运行选择的归档。
CREATE TABLE IF NOT EXISTS spk_build_task_archives (
    task_id TEXT NOT NULL REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    input_name TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    PRIMARY KEY (task_id, input_name)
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
CREATE INDEX IF NOT EXISTS idx_build_tasks_project_history ON spk_build_tasks(project_id, queued_at, id);
CREATE INDEX IF NOT EXISTS idx_publication_artifact ON spk_publication_events(artifact_id, new_state, occurred_at);
CREATE INDEX IF NOT EXISTS idx_upstream_import_artifact ON upstream_imports(artifact_id);
CREATE INDEX IF NOT EXISTS idx_external_import_artifact ON spk_external_imports(artifact_id);
CREATE INDEX IF NOT EXISTS idx_artifacts_created ON spk_artifacts(created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_artifacts_state_created ON spk_artifacts(state, created_at DESC, id DESC);

-- SQLite 中可查询的表和字段中文说明。
CREATE TABLE IF NOT EXISTS spk_build_step_limits (
    revision_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    timeout_seconds INTEGER CHECK (timeout_seconds BETWEEN 1 AND 3600),
    cpu_percent INTEGER CHECK (cpu_percent BETWEEN 10 AND 100),
    memory_mib INTEGER CHECK (memory_mib BETWEEN 64 AND 1024),
    pids INTEGER CHECK (pids BETWEEN 16 AND 128),
    tmp_mib INTEGER CHECK (tmp_mib BETWEEN 8 AND 256),
    file_mib INTEGER CHECK (file_mib BETWEEN 1 AND 512),
    PRIMARY KEY (revision_id,position),
    FOREIGN KEY (revision_id,position) REFERENCES spk_build_pipeline_stages(revision_id,position) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS spk_schema_comments (
    table_name TEXT NOT NULL,
    column_name TEXT NOT NULL DEFAULT '',
    description TEXT NOT NULL CHECK (length(trim(description)) > 0),
    PRIMARY KEY (table_name, column_name)
);

INSERT INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_artifacts', '', '套件安装包、版本、兼容范围和发布状态。'),
    ('spk_artifacts', 'id', '产物记录标识'),
    ('spk_artifacts', 'package_id', 'SPK INFO 声明的套件标识'),
    ('spk_artifacts', 'version', '安装包完整版本号'),
    ('spk_artifacts', 'arch', '套件支持的处理器架构'),
    ('spk_artifacts', 'display_name', '套件显示名称'),
    ('spk_artifacts', 'sha256', '安装包文件的 SHA-256 摘要'),
    ('spk_artifacts', 'size_bytes', '安装包文件大小（字节）'),
    ('spk_artifacts', 'state', '安装包当前发布状态'),
    ('spk_artifacts', 'created_at', '产物入库时间（UTC）'),
    ('spk_artifacts', 'manual_upload', '是否由管理员手动上传，1 表示是'),
    ('spk_artifacts', 'maintainer', '套件作者或维护者'),
    ('spk_artifacts', 'description', '套件用途说明，优先保存简体中文说明'),
    ('spk_artifacts', 'minimum_dsm', '最低兼容 DSM 版本'),
    ('spk_artifacts', 'maximum_dsm', '最高兼容 DSM 版本'),
    ('spk_artifacts', 'models', '允许安装的群晖机型'),
    ('spk_artifacts', 'excluded_models', '排除的群晖机型'),
    ('spk_artifacts', 'excluded_architectures', '排除的处理器架构'),

    ('spk_deleted_publication_highs', '', '已删除的公开安装包按套件和架构保留的最高数字版本，仅用于自动发布比较。'),
    ('spk_deleted_publication_highs', 'package_id', '套件标识'),
    ('spk_deleted_publication_highs', 'arch', '套件声明的目标架构'),
    ('spk_deleted_publication_highs', 'version', '已删除的最高公开发布版本号'),
    ('spk_automatic_publication_holds', '', '套件源版本回退后的自动发布暂停状态。'),
    ('spk_automatic_publication_holds', 'package_id', '暂停自动发布的套件标识'),
    ('spk_automatic_publication_holds', 'held_by', '执行暂停操作的账号'),
    ('spk_automatic_publication_holds', 'held_at', '暂停时间（UTC）'),
    ('spk_dsm_acceptance_sources', '', '单个套件限时向 DS920+ 提供的验收版本。'),
    ('spk_dsm_acceptance_sources', 'package_id', '验收源服务的套件标识'),
    ('spk_dsm_acceptance_sources', 'token_hash', '访问凭据的 SHA-256 摘要'),
    ('spk_dsm_acceptance_sources', 'artifact_id', '当前提供的安装包记录标识'),
    ('spk_dsm_acceptance_sources', 'expires_at', '验收地址过期时间（Unix 毫秒）'),

    ('upstream_projects', '', '上游 Git 项目及候选版本的检测配置。'),
    ('spk_upstream_resource_revisions', '', '可由流水线引用的不可变上游资源修订。'),
    ('spk_upstream_resource_revisions', 'id', '每份资源修订的唯一标识'),
    ('spk_upstream_resource_revisions', 'resource_id', '资源在修订之间保持稳定的标识'),
    ('spk_upstream_resource_revisions', 'revision', '从一开始累加的资源修订号'),
    ('spk_upstream_resource_revisions', 'name', '资源显示名称'),
    ('spk_upstream_resource_revisions', 'type', '资源来源和输出类型'),
    ('spk_upstream_resource_revisions', 'location_json', '资源的地址、版本选择与校验摘要'),
    ('spk_upstream_resource_revisions', 'archived', '是否为归档记录'),
    ('spk_upstream_resource_revisions', 'updated_at', '修订保存时间，Unix 毫秒'),
    ('spk_upstream_resource_checks', '', '正式发行资源的跟踪序列和检查状态'),
    ('spk_upstream_resource_checks', 'revision_id', '已验证的资源修订标识'),
    ('spk_upstream_resource_checks', 'series_id', '同一来源连续跟踪的首次修订标识'),
    ('spk_upstream_resource_checks', 'checked_at', '最近一次检查的 Unix 毫秒'),
    ('spk_upstream_resource_checks', 'error', '最近一次失败的安全提示，成功时为空'),
    ('upstream_projects', 'id', '上游项目标识'),
    ('upstream_projects', 'name', '项目显示名称'),
    ('upstream_projects', 'repository', '上游 Git 仓库地址'),
    ('upstream_projects', 'source', '候选版本来源类型'),
    ('upstream_projects', 'ref_name', '指定分支或标签名称'),
    ('upstream_projects', 'fallback_branch', '无匹配发行版时使用的备用分支'),
    ('upstream_projects', 'deployment_policy', '应用的原生或容器部署策略'),
    ('upstream_projects', 'include_prereleases', '是否纳入预发布版本，1 表示纳入'),
    ('upstream_projects', 'release_asset_suffix', '匹配 Release 附件的文件名后缀'),
    ('upstream_projects', 'package_developer', '写入 SPK 的可选开发者名称'),
    ('upstream_projects', 'package_developer_url', '公开的上游开发者网页'),
    ('upstream_projects', 'package_publisher', '覆盖平台默认值的发布人员名称'),
    ('upstream_projects', 'package_icon_path', '固定 Git 提交内的图标相对路径'),
    ('upstream_projects', 'package_icon_upload', '上传 PNG 或 JPEG 图标的 Base64 内容'),

    ('upstream_observations', '', '上游项目最近一次成功检测的候选版本。'),
    ('upstream_observations', 'id', '上游项目标识'),
    ('upstream_observations', 'configuration', '用于判断候选是否变更的检测配置快照'),
    ('upstream_observations', 'source', '检测到的候选版本来源类型'),
    ('upstream_observations', 'ref_name', '候选分支、标签或发行版引用'),
    ('upstream_observations', 'commit_sha', '候选版本对应的 Git 提交 SHA'),
    ('upstream_observations', 'checked_at', '最近成功检测时间（UTC）'),

    ('upstream_observation_assets', '', '最近一次上游候选携带的发行附件及版本标记。'),
    ('upstream_observation_assets', 'project_id', '上游项目标识'),
    ('upstream_observation_assets', 'assets_json', '发行附件列表和候选版本标记的 JSON'),

    ('upstream_analysis_reports', '', '项目固定提交的分析报告和最新失败摘要。'),
    ('upstream_analysis_reports', 'project_id', '报告所属的上游项目标识'),
    ('upstream_analysis_reports', 'repository', '被分析的仓库地址'),
    ('upstream_analysis_reports', 'commit_sha', '报告绑定的 Git 提交 SHA'),
    ('upstream_analysis_reports', 'credential_id', '仓库访问配置标识，不保存凭证内容'),
    ('upstream_analysis_reports', 'report_json', '最近成功的构建入口、候选模板及待核对项'),
    ('upstream_analysis_reports', 'analyzed_at', '最近成功的分析时间（UTC）'),
    ('upstream_analysis_reports', 'attempted_at', '最近发起分析的时间（Unix 毫秒）'),
    ('upstream_analysis_reports', 'error_code', '最近一次分析失败的业务错误码'),
    ('upstream_analysis_reports', 'error_message', '最近一次分析失败的脱敏说明'),

    ('upstream_check_failures', '', '上游版本检测的失败记录。'),
    ('upstream_check_failures', 'id', '检测失败记录标识'),
    ('upstream_check_failures', 'project_id', '上游项目标识'),
    ('upstream_check_failures', 'error_code', '平台检测错误码'),
    ('upstream_check_failures', 'message', '检测失败原因'),
    ('upstream_check_failures', 'occurred_at', '检测失败时间（Unix 毫秒）'),

    ('upstream_imports', '', '从上游发行附件导入的 SPK 来源记录。'),
    ('upstream_imports', 'id', '导入记录标识'),
    ('upstream_imports', 'project_id', '发行附件所属上游项目标识'),
    ('upstream_imports', 'artifact_id', '已入库安装包产物标识'),
    ('upstream_imports', 'release_tag', '发行版标签'),
    ('upstream_imports', 'commit_sha', '发行版对应的 Git 提交 SHA'),
    ('upstream_imports', 'asset_name', '原始附件文件名'),
    ('upstream_imports', 'download_url', '原始附件下载地址'),
    ('upstream_imports', 'sha256', '下载并校验的安装包 SHA-256 摘要'),
    ('upstream_imports', 'imported_at', '导入完成时间（UTC）'),
    ('upstream_workflows', '', '按项目保存的可视化更新流水线。'),
    ('upstream_workflows', 'project_id', '流程所属上游项目'),
    ('upstream_workflows', 'scheduled', '是否由该项目的定时检测触发'),
    ('upstream_workflows', 'revision', '流程修订标识'),
    ('upstream_workflows', 'steps_json', '有序的步骤类型及参数'),
    ('upstream_workflow_toolchain_migrations', '', '保留调度去重历史的应用工具锁迁移。'),
    ('upstream_workflow_toolchain_migrations', 'project_id', '所属项目'),
    ('upstream_workflow_toolchain_migrations', 'revision', '切换后的流程修订'),
    ('upstream_workflow_toolchain_migrations', 'previous_revision', '切换前的流程修订'),
    ('upstream_workflow_toolchain_migrations', 'from_recipe', '原应用构建配方修订'),
    ('upstream_workflow_toolchain_migrations', 'to_recipe', '新应用构建配方修订'),
    ('upstream_workflow_toolchain_migrations', 'actor', '操作管理员'),
    ('upstream_workflow_toolchain_migrations', 'changed_at', '迁移时间（Unix 毫秒）'),
    ('upstream_workflow_tag_only', '', '仅在出现新标签时触发流水线的项目。'),
    ('upstream_workflow_tag_only', 'project_id', '选择仅跟踪标签名的项目'),
    ('upstream_workflow_creators', '', '流水线创建人及默认人工审批账号。'),
    ('upstream_workflow_creators', 'project_id', '所属流水线项目'),
    ('upstream_workflow_creators', 'username', '创建人账号'),
    ('upstream_workflow_schedules', '', '流水线触发节点的日历调度。'),
    ('upstream_workflow_schedules', 'project_id', '流水线所属项目'),
    ('upstream_workflow_schedules', 'rule_json', '可编辑时间规则和生成的 Cron'),
    ('upstream_workflow_schedules', 'next_check_at', '下次触发时间（Unix 毫秒）'),
    ('upstream_workflow_entries', '', '按分支配置的触发节点。'),
    ('upstream_workflow_entries', 'project_id', '流水线所属项目'),
    ('upstream_workflow_entries', 'id', '触发节点标识'),
    ('upstream_workflow_entries', 'rule_json', '触发规则、启动分支和日历配置'),
    ('upstream_workflow_entries', 'next_at', '下次触发时间（Unix 毫秒）'),
    ('upstream_workflow_entries', 'last_checked_at', '上次触发检查时间（Unix 毫秒）'),
    ('upstream_workflow_triggers', '', '项目流水线外部触发入口。'),
    ('upstream_workflow_triggers', 'project_id', '对应项目配置'),
    ('upstream_workflow_triggers', 'digest', '项目专用令牌的 SHA-256 摘要'),
    ('upstream_workflow_runs', '', '已固定输入的单次更新流水线运行记录。'),
    ('upstream_workflow_runs', 'id', '按项目、修订和上游候选确定的运行标识'),
    ('upstream_workflow_runs', 'project_id', '运行所属上游项目'),
    ('upstream_workflow_runs', 'revision', '运行固定的流程修订'),
    ('upstream_workflow_runs', 'steps_json', '本次运行固定的步骤配置'),
    ('upstream_workflow_runs', 'candidate_json', '本次运行的 Git 提交及发行附件快照'),
    ('upstream_workflow_runs', 'state', '运行当前状态'),
    ('upstream_workflow_runs', 'next_step', '即将执行或等待中的步骤序号'),
    ('upstream_workflow_runs', 'artifact_id', '当前运行关联安装包'),
    ('upstream_workflow_runs', 'build_id', '当前运行关联构建任务'),
    ('upstream_workflow_runs', 'message', '等待原因或执行失败说明'),
    ('upstream_workflow_runs', 'created_at', '创建时间（Unix 毫秒）'),
    ('upstream_workflow_runs', 'available_at', '下次可执行时间或运行领取截止时间（Unix 毫秒）'),
    ('upstream_workflow_runtime', '', '一次运行的节点状态和产物快照。'),
    ('upstream_workflow_runtime', 'run_id', '所属流水线运行'),
    ('upstream_workflow_runtime', 'nodes_json', '各节点的执行时间、重试次数、状态和产物标识'),
    ('upstream_workflow_node_templates', '', '工作台可复用的脚本节点定义。'),
    ('upstream_workflow_node_templates', 'id', '节点库记录标识'),
    ('upstream_workflow_node_templates', 'name', '节点库显示名称'),
    ('upstream_workflow_node_templates', 'image', 'Worker 执行脚本时固定的镜像'),
    ('upstream_workflow_node_templates', 'work_directory', '脚本在源码内的工作目录'),
    ('upstream_workflow_node_templates', 'command', '在 Worker 沙箱中执行的命令'),
    ('upstream_workflow_node_contracts', '', '可复用脚本节点的值端口、默认值和文件端口。'),
    ('upstream_workflow_node_contracts', 'template_id', '节点库记录标识'),
    ('upstream_workflow_node_contracts', 'contract_json', '与流水线实例绑定无关的端口定义'),

    ('upstream_workflow_node_runtimes', '', '自定义节点的运行环境，旧节点默认 Bash。'),
    ('upstream_workflow_node_runtimes', 'template_id', '所属节点模板'),
    ('upstream_workflow_node_runtimes', 'runtime', '脚本运行环境'),

    ('spk_build_script_values', '', '脚本节点固定的类型化输入与输出。'),
    ('spk_build_script_values', 'task_id', '对应脚本任务'),
    ('spk_build_script_values', 'spec_json', '已解析输入与输出声明'),
    ('spk_build_script_values', 'outputs_json', '随成功状态保存的 JSON 输出值'),
    ('spk_build_script_io', '', '脚本构建任务固定的文件交接配置。'),
    ('spk_build_script_io', 'task_id', '脚本任务'),
    ('spk_build_script_io', 'produces_file', '是否要求任务生成文件'),
    ('spk_build_script_inputs', '', '已固定的上游脚本文件和本地输入名。'),
    ('spk_build_script_inputs', 'task_id', '消费文件的脚本任务'),
    ('spk_build_script_inputs', 'name', '容器内输入名'),
    ('spk_build_script_inputs', 'source_task_id', '生成文件的同次运行任务'),
    ('spk_build_script_outputs', '', '脚本节点生成的普通文件。'),
    ('spk_build_script_outputs', 'task_id', '生成文件的脚本任务'),
    ('spk_build_script_outputs', 'content', '文件字节'),
    ('spk_build_script_outputs', 'sha256', '内容摘要'),

    ('spk_build_scripts', '', '独立 Worker 脚本的固定输入。'),
    ('spk_build_scripts', 'task_id', '对应构建队列任务'),
    ('spk_build_scripts', 'image', '固定的容器镜像摘要'),
    ('spk_build_scripts', 'work_directory', '源码内工作目录'),
    ('spk_build_scripts', 'command', 'Worker 在容器内执行的检查命令'),
    ('spk_build_tasks', '', '构建任务的固定输入、执行状态、租约及结果。'),
    ('spk_build_tasks', 'id', '构建任务标识'),
    ('spk_build_tasks', 'project_id', '构建所属上游项目标识'),
    ('spk_build_tasks', 'repository', '入队时固定的 Git 仓库地址'),
    ('spk_build_tasks', 'source', '入队时的候选版本来源类型'),
    ('spk_build_tasks', 'ref_name', '入队时的分支或标签引用'),
    ('spk_build_tasks', 'commit_sha', '用于构建的固定 Git 提交 SHA'),
    ('spk_build_tasks', 'image', '构建镜像摘要或本地镜像标识'),
    ('spk_build_tasks', 'state', '构建任务当前状态'),
    ('spk_build_tasks', 'queued_at', '任务入队时间（UTC）'),
    ('spk_build_tasks', 'lease_id', '当前尝试的租约标识，远程节点记录认证账号和租约 UUID'),
    ('spk_build_tasks', 'lease_until', '租约有效期截止时间（Unix 毫秒）'),
    ('spk_build_tasks', 'artifact_id', '成功构建后入库的 SPK 产物标识'),
    ('spk_build_tasks', 'pipeline_revision_id', '入队时选定且已审批的流水线修订标识'),
    ('spk_build_tasks', 'package_version', '托管流水线写入 INFO 的版本号，或仓库脚本产物的预期版本'),
    ('spk_build_tasks', 'recipe_sha256', '仓库自带构建脚本的 SHA-256 摘要'),
    ('spk_build_tasks', 'automatic_task', '是否仍由自动构建策略管理，1 表示是'),
    ('spk_build_tasks', 'https_git_required', '是否需要支持 HTTPS Git 取码的执行端，1 表示需要'),
    ('spk_build_tasks', 'git_credential_id', '入队时绑定的 Git 凭证标识'),
    ('spk_build_application_versions', '', '提交构建时明确填写的应用版本快照。'),
    ('spk_build_application_versions', 'task_id', '关联的构建任务标识'),
    ('spk_build_application_versions', 'application_version', '维护者确认的独立应用版本'),

    ('spk_admin_accounts', '', '平台登录账号及其密码哈希。'),
    ('spk_admin_accounts', 'username', '平台登录用户名'),
    ('spk_admin_accounts', 'password_hash', '经密码编码器处理的密码哈希'),

    ('spk_ai_providers', '', 'AI 服务接入配置及加密密钥。'),
    ('spk_ai_providers', 'name', 'AI 服务配置名称'),
    ('spk_ai_providers', 'base_url', 'AI 服务 API 基础地址'),
    ('spk_ai_providers', 'model', '调用的模型标识'),
    ('spk_ai_providers', 'timeout_seconds', '单次请求超时（秒）'),
    ('spk_ai_providers', 'enabled', '是否启用此 AI 服务'),
    ('spk_ai_providers', 'encrypted_key', '加密保存的 AI API 密钥'),
    ('spk_ai_provider_protocols', '', 'AI 服务使用的接口协议。'),
    ('spk_ai_provider_protocols', 'provider_name', '所属 AI 服务的名称'),
    ('spk_ai_provider_models', '', '管理员从模型目录选中的模型。'),
    ('spk_ai_provider_models', 'provider_name', '所属 AI 服务的名称'),
    ('spk_ai_provider_models', 'model_ids', '模型标识数组，默认模型另由服务配置保存'),
    ('spk_ai_mcp_servers', '', '生成助手可连接的 MCP 服务。'),
    ('spk_ai_mcp_servers', 'name', 'MCP 服务的唯一名称'),
    ('spk_ai_mcp_servers', 'endpoint', '服务的 Streamable HTTP 地址'),
    ('spk_ai_mcp_servers', 'encrypted_token', '加密保存的可选访问令牌'),
    ('spk_ai_mcp_servers', 'allowed_tools', '管理员授权的只读工具名称数组'),
    ('spk_mcp_access_tokens', '', '供外部 AI 调用平台 MCP 工具的项目令牌。'),
    ('spk_mcp_access_tokens', 'id', '令牌管理标识'),
    ('spk_mcp_access_tokens', 'name', '管理员设置的凭据名称'),
    ('spk_mcp_access_tokens', 'project_id', '允许访问的单个项目'),
    ('spk_mcp_access_tokens', 'token_digest', '随机令牌的 SHA-256 摘要'),
    ('spk_mcp_access_tokens', 'trigger_allowed', '是否允许触发项目流水线'),
    ('spk_mcp_access_tokens', 'issued_at', '签发时间，Unix 毫秒'),
    ('spk_mcp_access_tokens', 'expires_at', '到期时间，Unix 毫秒'),
    ('spk_mcp_access_tokens', 'revoked_at', '已撤销的时间，Unix 毫秒'),
    ('spk_ai_skills', '', '管理员维护的 AI 生成补充说明。'),
    ('spk_ai_skills', 'name', '补充 Skill 的唯一名称'),
    ('spk_ai_skills', 'instructions', '生成脚本和画布时可选的 Markdown 说明'),
    ('spk_ai_provider_protocols', 'protocol', '该服务使用的请求和响应协议'),

    ('spk_ai_recipe_calls', '', '候选配方生成的 AI 调用审计及用量。'),
    ('spk_ai_recipe_calls', 'id', 'AI 调用记录标识'),
    ('spk_ai_recipe_calls', 'project_id', '配方所属上游项目标识'),
    ('spk_ai_recipe_calls', 'commit_sha', '分析的 Git 提交 SHA'),
    ('spk_ai_recipe_calls', 'provider', '本次调用的 AI 服务配置名称'),
    ('spk_ai_recipe_calls', 'model', '本次实际使用的模型'),
    ('spk_ai_recipe_calls', 'started_at', '调用开始时间（Unix 毫秒）'),
    ('spk_ai_recipe_calls', 'elapsed_millis', '调用耗时（毫秒）'),
    ('spk_ai_recipe_calls', 'status', '调用处理结果'),
    ('spk_ai_recipe_calls', 'error_code', '失败时的平台错误码'),
    ('spk_ai_recipe_calls', 'prompt_tokens', '提供方报告的输入令牌数'),
    ('spk_ai_recipe_calls', 'completion_tokens', '提供方报告的输出令牌数'),

    ('spk_ai_recipe_policies', '', '按项目设置的 AI 配方服务顺序与用量上限。'),
    ('spk_ai_recipe_policies', 'project_id', '策略所属上游项目标识'),
    ('spk_ai_recipe_policies', 'provider_order', '按优先级排列的 AI 服务名称列表'),
    ('spk_ai_recipe_policies', 'daily_calls', '每日允许的调用次数'),
    ('spk_ai_recipe_policies', 'max_output_tokens', '每次调用的最大输出令牌数'),

    ('spk_script_replays', '', '独立脚本试构建的审阅与证据，删除原任务不解除隔离。'),
    ('spk_script_replays', 'task_id', '重放任务标识'),
    ('spk_script_replays', 'repair_id', '已审核范围内的修复建议'),
    ('spk_script_replays', 'requested_by', '提交独立脚本试构建的管理员'),
    ('spk_script_replays', 'result_sha256', '校验通过的脚本固定输入和执行阶段摘要'),
    ('spk_script_replays', 'approved_by', '审核已通过脚本修复建议的管理员'),
    ('spk_build_replays', '', 'AI 修复试构建的未审批修订和校验凭据。'),
    ('spk_build_replays', 'revision_id', '本次试构建产生的不可变修订'),
    ('spk_build_replays', 'repair_id', '采用的 AI 修复建议'),
    ('spk_build_replays', 'task_id', '与生产任务隔离的试构建标识'),
    ('spk_build_replays', 'requested_by', '提交试构建的管理员'),
    ('spk_build_replays', 'result_sha256', '试构建成功后校验的输出摘要，不保存输出文件'),
    ('spk_ai_recipe_repairs', '', '构建失败后的 AI 修复建议及字段差异。'),
    ('spk_ai_recipe_repairs', 'id', '修复建议记录标识'),
    ('spk_ai_recipe_repairs', 'task_id', '发生失败的构建任务标识'),
    ('spk_ai_recipe_repairs', 'revision_id', '建议基于的原流水线修订标识'),
    ('spk_ai_recipe_repairs', 'started_at', '建议生成开始时间（Unix 毫秒）'),
    ('spk_ai_recipe_repairs', 'status', '建议生成结果'),
    ('spk_ai_recipe_repairs', 'changes', '建议修改字段及前后值的 JSON'),

    ('spk_admin_setup', '', '首个管理员注册的占用标记。'),
    ('spk_admin_setup', 'id', '首位管理员注册使用的固定单行主键'),

    ('spk_account_roles', '', '平台账号与业务角色的绑定。'),
    ('spk_account_roles', 'username', '平台登录用户名'),
    ('spk_account_roles', 'account_role', '账号在平台上的业务角色'),

    ('spk_account_audit', '', '登录和密码修改等账号操作的审计记录。'),
    ('spk_account_audit', 'id', '账号审计记录标识'),
    ('spk_account_audit', 'username', '触发操作的用户名，可能为空'),
    ('spk_account_audit', 'action', '账号操作类型'),
    ('spk_account_audit', 'occurred_at', '操作发生时间（Unix 毫秒）'),

    ('spk_external_imports', '', '从第三方套件源导入安装包的来源及校验结果。'),
    ('spk_external_imports', 'id', '第三方导入记录标识'),
    ('spk_external_imports', 'artifact_id', '导入后入库的 SPK 产物标识'),
    ('spk_external_imports', 'source_url', '第三方套件源地址'),
    ('spk_external_imports', 'md5', '第三方源声明并经验证的 MD5 摘要'),
    ('spk_external_imports', 'sha256', '实际导入文件的 SHA-256 摘要'),
    ('spk_external_imports', 'imported_at', '导入完成时间（Unix 毫秒）'),

    ('spk_downloads', '', '套件下载请求记录，用于统计请求次数。'),
    ('spk_downloads', 'artifact_id', '被请求下载的 SPK 产物标识'),
    ('spk_downloads', 'id', '下载请求记录标识'),
    ('spk_downloads', 'requested_at', '下载请求时间（Unix 毫秒）'),

    ('upstream_schedules', '', '按项目保存的上游检测间隔及下次检测时间。'),
    ('upstream_schedules', 'project_id', '上游项目标识'),
    ('upstream_schedules', 'interval_minutes', '项目检测间隔（分钟），0 表示跟随平台'),
    ('upstream_schedules', 'next_check_at', '下次检测时间（Unix 毫秒）'),

    ('spk_catalog_credits', '', '指定安装包版本的公开目录署名，不改写 SPK。'),
    ('spk_catalog_credits', 'artifact_id', '安装包记录标识'),
    ('spk_catalog_credits', 'developer', '原始开发者名称'),
    ('spk_catalog_credits', 'developer_url', '上游仓库链接'),
    ('spk_catalog_credits', 'publisher', '平台发布者名称'),
    ('spk_dsm_categories', '', '同一套件在正式源和验收源共用的 DSM 分类。'),
    ('spk_dsm_categories', 'package_id', 'SPK INFO 声明的套件标识'),
    ('spk_dsm_categories', 'categories', '按标准顺序排列、以逗号分隔的 DSM 分类标识'),
    ('spk_package_categories', '', '同一套件各版本共用的分类。'),
    ('spk_package_categories', 'package_id', 'SPK INFO 声明的套件标识'),
    ('spk_package_categories', 'category', '管理员设置的套件分类'),

    ('spk_build_failures', '', '构建任务最近一次记录的失败阶段。'),
    ('spk_build_failures', 'task_id', '发生失败的构建任务标识'),
    ('spk_build_failures', 'lease_id', '失败尝试的 Worker 租约标识'),
    ('spk_build_failures', 'failure_stage', '触发失败的构建阶段标识'),

    ('spk_build_pipeline_revisions', '', '流水线修订、审批和 SPK 组包配置。'),
    ('spk_build_pipeline_revisions', 'id', '流水线修订标识'),
    ('spk_build_pipeline_revisions', 'project_id', '流水线所属的上游项目标识'),
    ('spk_build_pipeline_revisions', 'template', '旧版主构建模板或当前组包来源的执行器类型'),
    ('spk_build_pipeline_revisions', 'image', '主模板或组包来源步骤使用的固定镜像'),
    ('spk_build_pipeline_revisions', 'work_directory', '主模板或组包来源步骤的源码相对工作目录'),
    ('spk_build_pipeline_revisions', 'artifact_path', '主模板或组包来源步骤的产物相对路径'),
    ('spk_build_pipeline_revisions', 'package_info', '组包时使用的 SPK INFO 内容'),
    ('spk_build_pipeline_revisions', 'package_icon', '创建流水线修订时固定的图标内容或仓库路径'),
    ('spk_build_pipeline_revisions', 'package_info_source', '未合并项目署名前的流水线 INFO 草稿，用于复制修订'),
    ('spk_build_pipeline_revisions', 'service_script', '写入套件的 DSM 启停脚本'),
    ('spk_build_pipeline_revisions', 'approved_by', '审批该修订的平台账号，空值表示待审批'),
    ('spk_build_pipeline_revisions', 'schema_version', '构建执行端识别的流水线配置格式版本'),
    ('spk_build_pipeline_revisions', 'pre_upgrade', 'DSM 安装升级前执行的脚本内容'),
    ('spk_build_pipeline_revisions', 'post_upgrade', 'DSM 安装升级后执行的脚本内容'),
    ('spk_build_pipeline_revisions', 'package_step', '用于 SPK 组包的产物来源步骤标识'),

    ('spk_build_recipe_versions', '', '构建配方目录中已发布的独立版本。'),
    ('spk_build_recipe_versions', 'recipe_key', '共享构建配方的标识'),
    ('spk_build_recipe_versions', 'version', '该配方自增的发布版本号'),
    ('spk_build_recipe_versions', 'revision_id', '固定的已审批来源流水线修订标识'),
    ('spk_build_recipe_versions', 'published_by', '发布配方版本的管理员账号'),
    ('spk_build_recipe_versions', 'published_at', '配方版本的发布时间，单位为毫秒'),

    ('upstream_git_credentials', '', '绑定 HTTPS 仓库来源的加密 Git 凭证。'),
    ('upstream_git_credentials', 'id', 'Git 凭证配置标识'),
    ('upstream_git_credentials', 'name', '凭证在管理台中的名称'),
    ('upstream_git_credentials', 'origin', '允许使用此凭证的 HTTPS 来源'),
    ('upstream_git_credentials', 'username', 'HTTPS Git 认证用户名'),
    ('upstream_git_credentials', 'encrypted_secret', '加密保存的 Git 密码或令牌'),
    ('upstream_git_credentials', 'enabled', '是否允许使用此凭证'),

    ('upstream_project_github_api', '', '项目的 GitHub API 凭证覆盖设置'),
    ('upstream_project_github_api', 'project_id', '使用 API 凭证的上游项目'),
    ('upstream_project_github_api', 'credential_id', '只用于 GitHub API 的凭证引用'),
    ('upstream_project_credentials', '', '上游项目绑定的 Git 凭证。'),
    ('upstream_project_credentials', 'project_id', '使用凭证的上游项目标识'),
    ('upstream_project_credentials', 'credential_id', '项目绑定的 Git 凭证标识'),

    ('spk_external_sources', '', '已配置的第三方 DSM 套件源。'),
    ('spk_external_sources', 'id', '第三方套件源标识'),
    ('spk_external_sources', 'name', '套件源显示名称'),
    ('spk_external_sources', 'url', '第三方 DSM 套件目录地址'),
    ('spk_external_sources', 'firmware', '查询该源时使用的 DSM 版本与构建号'),

    ('spk_external_source_tokens', '', '第三方套件源的目录认证令牌。'),
    ('spk_external_source_tokens', 'source_id', '第三方套件源标识'),
    ('spk_external_source_tokens', 'source_url', '允许发送令牌的已绑定源地址'),
    ('spk_external_source_tokens', 'ciphertext', '加密保存的目录 Bearer 令牌'),

    ('spk_external_source_matrices', '', '一个第三方套件源的 DSM 查询目标矩阵。'),
    ('spk_external_source_matrices', 'source_id', '第三方套件源标识'),
    ('spk_external_source_matrices', 'targets_json', 'DSM 查询目标列表的 JSON'),

    ('spk_external_source_sync', '', '第三方套件源发现任务的调度配置和最近结果。'),
    ('spk_external_source_sync', 'source_id', '第三方套件源标识'),
    ('spk_external_source_sync', 'interval_minutes', '同步发现间隔（分钟）'),
    ('spk_external_source_sync', 'next_check', '下次计划同步时间（Unix 毫秒）'),
    ('spk_external_source_sync', 'claim_id', '本轮同步的任务领取标识'),
    ('spk_external_source_sync', 'checked_at', '最近同步检测时间（Unix 毫秒）'),
    ('spk_external_source_sync', 'outcome', '最近一次同步结果'),
    ('spk_external_source_sync', 'error_code', '最近一次同步失败的错误码'),
    ('spk_external_source_sync', 'variant_count', '最近同步扫描到的套件变体数'),
    ('spk_external_source_sync', 'removed_count', '最近同步发现已移除的套件变体数'),
    ('spk_external_source_sync', 'fingerprints', '用于比对目录变更的套件内容指纹集合'),

    ('spk_external_source_draft_rules', '', '第三方套件自动下载为待审草稿的规则和处理进度。'),
    ('spk_external_source_draft_rules', 'id', '自动导入规则标识'),
    ('spk_external_source_draft_rules', 'source_id', '规则所属第三方套件源标识'),
    ('spk_external_source_draft_rules', 'source_url', '规则绑定的套件源地址'),
    ('spk_external_source_draft_rules', 'package_id', '目标套件标识'),
    ('spk_external_source_draft_rules', 'arch', '目标处理器架构'),
    ('spk_external_source_draft_rules', 'use_download_token', '下载时是否使用已绑定的套件源令牌'),
    ('spk_external_source_draft_rules', 'last_version', '最近处理的套件版本'),
    ('spk_external_source_draft_rules', 'last_md5', '最近处理的安装包 MD5 摘要'),

    ('spk_runtime_checks', '', '针对确定安装包内容的 DSM 实机验证结果。'),
    ('spk_runtime_checks', 'id', '实机验证记录标识'),
    ('spk_runtime_checks', 'artifact_id', '接受验证的 SPK 产物标识'),
    ('spk_runtime_checks', 'sha256', '被验证安装包的 SHA-256 摘要'),
    ('spk_runtime_checks', 'firmware', '执行验证的 DSM 版本与构建号'),
    ('spk_runtime_checks', 'result', '实机验证结果'),
    ('spk_runtime_checks', 'notes', '实机验证备注'),
    ('spk_runtime_checks', 'actor', '记录验证结果的平台账号'),
    ('spk_runtime_checks', 'checked_at', '实机验证记录时间（UTC）'),

    ('spk_external_source_release_rules', '', '第三方套件自动发布时采用的实机验证门槛。'),
    ('spk_external_source_release_rules', 'rule_id', '关联的第三方套件自动导入规则标识'),
    ('spk_external_source_release_rules', 'firmware', '发布前要求验证的 DSM 版本与构建号'),
    ('spk_external_source_release_rules', 'artifact_id', '规则跟踪的 SPK 产物标识'),

    ('spk_platform_events', '', '上游检测、同步和套件发布等平台业务事件。'),
    ('spk_platform_events', 'id', '平台事件标识'),
    ('spk_platform_events', 'category', '事件所属业务类别'),
    ('spk_platform_events', 'subject_id', '事件对应的业务对象标识'),
    ('spk_platform_events', 'outcome', '事件处理结果或类型编码'),
    ('spk_platform_events', 'error_code', '事件关联的平台错误码'),
    ('spk_platform_events', 'occurred_at', '事件发生时间（Unix 毫秒）'),

    ('spk_platform_event_reads', '', '按账号保存各类平台事件的已读标记。'),
    ('spk_platform_event_reads', 'username', '已读操作所属用户名'),
    ('spk_platform_event_reads', 'category', '已读事件的类别'),
    ('spk_platform_event_reads', 'event_id', '已读平台事件标识'),

    ('spk_webhook_deliveries', '', '平台事件的 Webhook 投递队列及重试状态。'),
    ('spk_webhook_deliveries', 'event_id', '被投递的平台事件标识'),
    ('spk_webhook_deliveries', 'destination_hash', '接收地址的摘要，用于匹配目标而不暴露地址'),
    ('spk_webhook_deliveries', 'category', '投递事件类别'),
    ('spk_webhook_deliveries', 'payload', '发送给接收方的事件 JSON'),
    ('spk_webhook_deliveries', 'state', '当前投递状态'),
    ('spk_webhook_deliveries', 'attempts', '已执行的投递尝试次数'),
    ('spk_webhook_deliveries', 'next_attempt', '下次计划投递时间（Unix 毫秒）'),
    ('spk_webhook_deliveries', 'claim_id', '本次投递的任务领取标识'),
    ('spk_webhook_deliveries', 'last_status', '最近一次响应的 HTTP 状态码'),

    ('spk_webhook_channels', '', 'Webhook 通道地址、订阅类别和认证配置。'),
    ('spk_webhook_channels', 'id', 'Webhook 通道标识'),
    ('spk_webhook_channels', 'name', '通道显示名称'),
    ('spk_webhook_channels', 'url', 'Webhook 接收地址'),
    ('spk_webhook_channels', 'categories', '通道订阅的平台事件类别集合'),
    ('spk_webhook_channels', 'enabled', '是否启用该通道，1 表示启用'),
    ('spk_webhook_channels', 'encrypted_token', '加密保存的 Webhook 认证令牌'),

    ('spk_build_attempt_phases', '', '每次构建尝试的阶段时间线。'),
    ('spk_build_attempt_phases', 'attempt_id', '单次构建尝试标识'),
    ('spk_build_attempt_phases', 'task_id', '阶段所属构建任务标识'),
    ('spk_build_attempt_phases', 'position', '阶段执行顺序，从 0 开始，-1 为尝试结束记录'),
    ('spk_build_attempt_phases', 'stage', '构建阶段标识或尝试结局'),
    ('spk_build_attempt_phases', 'elapsed_millis', '从尝试开始到该阶段或结束的累计耗时（毫秒），-1 表示结束耗时未记录'),
    ('spk_build_attempt_phases', 'finished_at', '构建尝试结束时间（UTC）'),

    ('spk_build_heartbeats', '', 'Worker 心跳及构建租约的最长执行窗口。'),
    ('spk_build_heartbeats', 'task_id', '构建任务标识'),
    ('spk_build_heartbeats', 'lease_id', '当前构建尝试的 Worker 租约标识'),
    ('spk_build_heartbeats', 'hard_until', '租约即使续期也不能超出的时间（Unix 毫秒）'),
    ('spk_build_heartbeats', 'heartbeat_at', '最近一次心跳时间（Unix 毫秒）'),

    ('spk_build_image_evidence', '', '构建尝试实际运行的容器镜像证据。'),
    ('spk_build_image_evidence', 'task_id', '构建任务标识'),
    ('spk_build_image_evidence', 'lease_id', '使用该镜像的 Worker 租约标识'),
    ('spk_build_image_evidence', 'image_id', '执行容器使用的实际镜像标识'),
    ('spk_build_image_evidence', 'image_platform', '实际镜像的操作系统及架构'),

    ('spk_build_automation', '', '项目自动构建、版本编号及发布策略。'),
    ('spk_build_automation', 'project_id', '策略所属上游项目标识'),
    ('spk_build_automation', 'pipeline_revision_id', '自动构建使用的已审批流水线修订标识'),
    ('spk_build_automation', 'version_base', '自动生成套件版本号的基础部分'),
    ('spk_build_automation', 'next_revision', '下一次构建使用的版本修订序号'),
    ('spk_build_automation', 'enabled', '是否启用此自动构建策略'),
    ('spk_build_automation', 'keep_latest', '是否以新任务替换旧的排队任务，1 表示是'),
    ('spk_build_automation', 'publish_firmware', '自动发布前要求通过实机验证的 DSM 版本与构建号'),

    ('spk_build_automation_baseline', '', '首次仅观察模式下用于判断版本变更的基准。'),
    ('spk_build_automation_baseline', 'project_id', '基准所属上游项目标识'),
    ('spk_build_automation_baseline', 'commit_sha', '首次只观察且暂不构建的 Git 提交 SHA'),

    ('spk_build_automation_runs', '', '自动构建使用的提交、修订和任务对应记录。'),
    ('spk_build_automation_runs', 'project_id', '上游项目标识'),
    ('spk_build_automation_runs', 'pipeline_revision_id', '执行时固定的流水线修订标识'),
    ('spk_build_automation_runs', 'commit_sha', '触发构建的 Git 提交 SHA'),
    ('spk_build_automation_runs', 'task_id', '自动创建的构建任务标识'),

    ('spk_build_attempt_logs', '', '按构建尝试保存的最近构建日志。'),
    ('spk_build_attempt_logs', 'task_id', '日志所属构建任务标识'),
    ('spk_build_attempt_logs', 'attempt_id', '日志所属单次构建尝试标识'),
    ('spk_build_attempt_logs', 'output', '构建执行端回传的日志预览和可选 gzip 日志归档'),

    ('spk_build_image_preparations', '', '构建镜像缓存任务、状态和最近一次校验结果。'),
    ('spk_build_image_preparations', 'id', '镜像缓存任务标识'),
    ('spk_build_image_preparations', 'image', '带固定 SHA-256 摘要的镜像仓库引用'),
    ('spk_build_image_preparations', 'state', '当前任务状态'),
    ('spk_build_image_preparations', 'actual_image_id', '执行端校验通过的本地镜像标识'),
    ('spk_build_image_preparations', 'failure', '缓存失败或超时的原因'),
    ('spk_build_image_preparations', 'updated_at', '状态更新时间（Unix 毫秒）'),
    ('spk_build_image_preparations', 'lease_id', '镜像任务的租约标识，远程节点记录认证账号和租约 UUID'),
    ('spk_build_image_preparations', 'lease_until', '租约到期时间（Unix 毫秒）'),

    ('spk_publication_events', '', '套件草稿审核、发布和下架等状态变更审计。'),
    ('spk_publication_events', 'id', '发布状态变更记录标识'),
    ('spk_publication_events', 'artifact_id', '状态发生变化的 SPK 产物标识'),
    ('spk_publication_events', 'previous_state', '变更前的发布状态'),
    ('spk_publication_events', 'new_state', '变更后的发布状态'),
    ('spk_publication_events', 'actor', '执行操作的账号或自动发布来源'),
    ('spk_publication_events', 'occurred_at', '状态变更时间（UTC）'),

    ('spk_build_stage_buildkit', '', '需要独立 BuildKit 环境的构建步骤。'),
    ('spk_build_stage_buildkit', 'revision_id', '所属流水线修订标识'),
    ('spk_build_stage_buildkit', 'position', '对应步骤的执行位置'),
    ('spk_build_stage_dependencies', '', '流水线修订中步骤固定使用的外部依赖归档。'),
    ('spk_build_stage_dependencies', 'revision_id', '所属流水线修订标识'),
    ('spk_build_stage_dependencies', 'position', '对应步骤的执行位置'),
    ('spk_build_stage_dependencies', 'sha256', '依赖归档文件的 SHA-256 摘要'),
    ('spk_build_stage_toolchains', '', '自动工具链的已审批版本与目标平台'),
    ('spk_build_stage_toolchains', 'revision_id', '构建修订'),
    ('spk_build_stage_toolchains', 'position', '步骤位置'),
    ('spk_build_stage_toolchains', 'template', '解析工具链的模板'),
    ('spk_build_stage_toolchains', 'toolchain_lock', '目标平台及锁定工具版本'),
    ('spk_build_stage_archive_inputs', '', '已审批步骤的命名依赖归档输入。'),
    ('spk_build_stage_archive_inputs', 'revision_id', '所属构建修订'),
    ('spk_build_stage_archive_inputs', 'position', '构建步骤位置'),
    ('spk_build_stage_archive_inputs', 'input_name', '工作流须提供的归档端口'),
    ('spk_build_task_info', '', '任务的组包元数据快照'),
    ('spk_build_task_info', 'task_id', '构建任务标识'),
    ('spk_build_task_info', 'package_info', '从已审批修订合入本次更新说明的 INFO，版本覆盖单独保存'),
    ('spk_build_release_assets', '', '构建使用的公开发行附件校验信息'),
    ('spk_build_release_assets', 'task_id', '构建任务标识'),
    ('spk_build_release_assets', 'name', '上游附件名'),
    ('spk_build_release_assets', 'size', '文件字节数'),
    ('spk_build_release_assets', 'digest', '上游 SHA-256'),
    ('spk_build_task_archives', '', '任务入队时固定的归档输入。'),
    ('spk_build_task_archives', 'task_id', '构建任务标识'),
    ('spk_build_task_archives', 'input_name', '经审批的归档端口名'),
    ('spk_build_task_archives', 'sha256', '本次任务使用的归档摘要'),
    ('spk_build_step_limits', '', '配方修订的步骤资源上限'),
    ('spk_build_step_limits', 'revision_id', '配方修订'),
    ('spk_build_step_limits', 'position', '步骤位置'),
    ('spk_build_step_limits', 'timeout_seconds', '时限（秒）'),
    ('spk_build_step_limits', 'cpu_percent', 'CPU（单核 %）'),
    ('spk_build_step_limits', 'memory_mib', '内存（MiB）'),
    ('spk_build_step_limits', 'pids', '进程数'),
    ('spk_build_step_limits', 'tmp_mib', '临时空间（MiB）'),
    ('spk_build_step_limits', 'file_mib', '单文件（MiB）'),
    ('spk_build_pipeline_stages', '', '流水线步骤、执行器和归档产物交接配置。'),
    ('spk_build_pipeline_stages', 'revision_id', '所属流水线修订标识'),
    ('spk_build_pipeline_stages', 'position', '步骤在该修订中的执行顺序'),
    ('spk_build_pipeline_stages', 'name', '步骤显示名称'),
    ('spk_build_pipeline_stages', 'image', '固定的步骤构建镜像摘要或镜像标识'),
    ('spk_build_pipeline_stages', 'work_directory', '步骤在源码中的相对工作目录'),
    ('spk_build_pipeline_stages', 'command', '自定义脚本内容，托管模板可为空'),
    ('spk_build_pipeline_stages', 'artifact_path', '步骤执行后需要归档的产物相对路径，v7 的 Bash 项目测试留空'),
    ('spk_build_pipeline_stages', 'executor', '该步骤使用的脚本或托管构建执行器类型'),
    ('spk_build_pipeline_stages', 'step_key', '修订内唯一的步骤标识，供输入和组包引用'),
    ('spk_build_pipeline_stages', 'input_steps', '该步骤引用的前序产物标识列表（JSON）'),

    ('spk_schema_comments', '', '数据库内保存的表和字段中文说明。'),
    ('spk_schema_comments', 'table_name', '被说明的 SQLite 表名'),
    ('spk_schema_comments', 'column_name', '被说明的字段名，空字符串表示整张表'),
    ('spk_schema_comments', 'description', '表或字段的中文用途说明')
ON CONFLICT (table_name, column_name) DO UPDATE
SET description = excluded.description
WHERE spk_schema_comments.description <> excluded.description;

CREATE TABLE IF NOT EXISTS upstream_workflow_notification_connections (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    channel TEXT NOT NULL,
    address TEXT,
    corporation TEXT,
    agent_id INTEGER,
    encrypted_secret TEXT
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_notification_connections', '', '流水线可选的通知连接及加密凭证。'),
    ('upstream_workflow_notification_connections', 'id', '通知连接标识'),
    ('upstream_workflow_notification_connections', 'name', '工作台展示的连接名称'),
    ('upstream_workflow_notification_connections', 'channel', '通知连接的协议类型'),
    ('upstream_workflow_notification_connections', 'address', '通用 Webhook 的受信 HTTPS 地址'),
    ('upstream_workflow_notification_connections', 'corporation', '企业微信应用所属的企业标识'),
    ('upstream_workflow_notification_connections', 'agent_id', '企业微信应用标识'),
    ('upstream_workflow_notification_connections', 'encrypted_secret', '服务端加密保存的投递凭证');

-- 管理端目录快照保留原始条目顺序，用于分页浏览和导入核对。
CREATE TABLE IF NOT EXISTS spk_external_catalog_snapshots (
    id TEXT PRIMARY KEY,
    owner TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    raw_catalog BLOB
);
CREATE INDEX IF NOT EXISTS idx_spk_external_catalog_snapshot_expiry
    ON spk_external_catalog_snapshots(expires_at);
CREATE INDEX IF NOT EXISTS idx_spk_external_catalog_snapshot_owner
    ON spk_external_catalog_snapshots(owner, expires_at DESC);
CREATE TABLE IF NOT EXISTS spk_external_catalog_snapshot_rows (
    snapshot_id TEXT NOT NULL REFERENCES spk_external_catalog_snapshots(id) ON DELETE CASCADE,
    ordinal INTEGER NOT NULL,
    package_id TEXT NOT NULL,
    version TEXT NOT NULL,
    display_name TEXT NOT NULL,
    download_url TEXT NOT NULL,
    size_bytes INTEGER,
    md5 TEXT,
    arch TEXT,
    targets_json TEXT,
    PRIMARY KEY (snapshot_id, ordinal)
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_external_catalog_snapshots', '', '管理端第三方套件目录的短期快照。'),
    ('spk_external_catalog_snapshots', 'id', '目录快照标识'),
    ('spk_external_catalog_snapshots', 'owner', '创建快照的管理员帐号'),
    ('spk_external_catalog_snapshots', 'expires_at', '快照过期时间（Unix 毫秒）'),
    ('spk_external_catalog_snapshots', 'raw_catalog', '用于核对导入条目的原始目录文件'),
    ('spk_external_catalog_snapshot_rows', '', '用于分页查找的第三方目录条目。'),
    ('spk_external_catalog_snapshot_rows', 'snapshot_id', '条目所属目录快照'),
    ('spk_external_catalog_snapshot_rows', 'ordinal', '条目在目录内的原始序号'),
    ('spk_external_catalog_snapshot_rows', 'package_id', '目录声明的套件标识'),
    ('spk_external_catalog_snapshot_rows', 'version', '目录声明的套件版本'),
    ('spk_external_catalog_snapshot_rows', 'display_name', '目录展示名称'),
    ('spk_external_catalog_snapshot_rows', 'download_url', '目录声明的安装包下载地址'),
    ('spk_external_catalog_snapshot_rows', 'size_bytes', '目录声明的文件大小（字节）'),
    ('spk_external_catalog_snapshot_rows', 'md5', '目录声明的安装包校验值'),
    ('spk_external_catalog_snapshot_rows', 'arch', '合并目录中的变体目标架构'),
    ('spk_external_catalog_snapshot_rows', 'targets_json', '合并目录中匹配该变体的目标列表');

CREATE TABLE IF NOT EXISTS spk_build_live_output (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_heartbeats(task_id) ON DELETE CASCADE,
    lease_id TEXT NOT NULL,
    phase TEXT NOT NULL,
    log_tail TEXT
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_live_output', '', '每个活跃构建最近一次心跳的阶段与日志片段。'),
    ('spk_build_live_output', 'task_id', '构建任务标识'),
    ('spk_build_live_output', 'lease_id', '当前 Worker 的任务租约'),
    ('spk_build_live_output', 'phase', '最近一次上报的构建阶段'),
    ('spk_build_live_output', 'log_tail', '构建过程中最近输出的一段有界预览');

CREATE TABLE IF NOT EXISTS upstream_workflow_notification_recipients (
    connection_id TEXT PRIMARY KEY REFERENCES upstream_workflow_notification_connections(id) ON DELETE CASCADE,
    recipient TEXT
);
INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_notification_recipients', '', '通知连接可复用的收件人。'),
    ('upstream_workflow_notification_recipients', 'connection_id', '关联的通知连接标识'),
    ('upstream_workflow_notification_recipients', 'recipient', '渠道中的默认收件人标识');

CREATE TABLE IF NOT EXISTS upstream_workflow_notification_preferences (
    project_id TEXT PRIMARY KEY REFERENCES upstream_workflows(project_id) ON DELETE CASCADE,
    configuration TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS upstream_workflow_notification_deliveries (
    id TEXT PRIMARY KEY,
    run_id TEXT NOT NULL REFERENCES upstream_workflow_runs(id) ON DELETE CASCADE,
    event_type TEXT NOT NULL,
    connection TEXT NOT NULL,
    payload TEXT NOT NULL,
    state TEXT NOT NULL,
    attempts INTEGER NOT NULL,
    available_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_workflow_delivery_queue
    ON upstream_workflow_notification_deliveries (state, available_at);
CREATE INDEX IF NOT EXISTS idx_workflow_delivery_run
    ON upstream_workflow_notification_deliveries (run_id, updated_at);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_notification_preferences', '', '流水线自动失败通知的投递配置。'),
    ('upstream_workflow_notification_preferences', 'project_id', '所属流水线'),
    ('upstream_workflow_notification_preferences', 'configuration', '连接标识、收件人与消息模板'),
    ('upstream_workflow_notification_deliveries', '', '按运行保留的自动通知投递队列和结果。'),
    ('upstream_workflow_notification_deliveries', 'id', '投递幂等标识'),
    ('upstream_workflow_notification_deliveries', 'run_id', '关联的流水线运行标识'),
    ('upstream_workflow_notification_deliveries', 'event_type', '触发投递的流程事件'),
    ('upstream_workflow_notification_deliveries', 'connection', '登记时的连接名称'),
    ('upstream_workflow_notification_deliveries', 'payload', '投递设置和经过选择的通知字段'),
    ('upstream_workflow_notification_deliveries', 'state', '投递队列状态'),
    ('upstream_workflow_notification_deliveries', 'attempts', '已领取的投递次数'),
    ('upstream_workflow_notification_deliveries', 'available_at', '下次可领取时间或当前租约截止时间'),
    ('upstream_workflow_notification_deliveries', 'updated_at', '投递状态更新时间');

CREATE TABLE IF NOT EXISTS upstream_workflow_run_timing (
    run_id TEXT PRIMARY KEY REFERENCES upstream_workflow_runs(id) ON DELETE CASCADE,
    started_at INTEGER NOT NULL,
    completed_at INTEGER,
    active_since INTEGER,
    active_ms INTEGER NOT NULL DEFAULT 0,
    approval_since INTEGER,
    approval_ms INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS upstream_workflow_schedule_checks (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    entry_id TEXT NOT NULL,
    entry_name TEXT,
    scheduled_at INTEGER NOT NULL,
    checked_at INTEGER NOT NULL,
    outcome TEXT NOT NULL,
    detail TEXT,
    ref TEXT,
    run_id TEXT REFERENCES upstream_workflow_runs(id) ON DELETE SET NULL
);
CREATE INDEX IF NOT EXISTS idx_workflow_schedule_starts
    ON upstream_workflow_schedule_checks(run_id) WHERE outcome = 'STARTED';
CREATE INDEX IF NOT EXISTS idx_workflow_schedule_checks_history
    ON upstream_workflow_schedule_checks(project_id, entry_id, scheduled_at DESC);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_run_timing', '', '流水线首次开始、执行时长和人工审批等待时间。'),
    ('upstream_workflow_run_timing', 'run_id', '运行标识'),
    ('upstream_workflow_run_timing', 'started_at', '首次被执行器领取的时间'),
    ('upstream_workflow_run_timing', 'completed_at', '本次运行最后进入终态的时间'),
    ('upstream_workflow_run_timing', 'active_since', '本段执行期间的起点'),
    ('upstream_workflow_run_timing', 'active_ms', '已结束的各段执行期间总毫秒数'),
    ('upstream_workflow_run_timing', 'approval_since', '当前人工审批等待区间的起点'),
    ('upstream_workflow_run_timing', 'approval_ms', '已结束的人工审批等待总毫秒数'),
    ('upstream_workflow_schedule_checks', '', '定时触发的逐次检测结果及其实际运行关联。'),
    ('upstream_workflow_schedule_checks', 'id', '触发检查标识'),
    ('upstream_workflow_schedule_checks', 'project_id', '所属项目标识'),
    ('upstream_workflow_schedule_checks', 'entry_id', '触发入口标识，空字符串为默认触发'),
    ('upstream_workflow_schedule_checks', 'entry_name', '触发时的入口名称'),
    ('upstream_workflow_schedule_checks', 'scheduled_at', '原定触发时间'),
    ('upstream_workflow_schedule_checks', 'checked_at', '领取本次调度的时间'),
    ('upstream_workflow_schedule_checks', 'outcome', '检查处理中、已启动、跳过或失败'),
    ('upstream_workflow_schedule_checks', 'detail', '可向管理员展示的触发结果说明'),
    ('upstream_workflow_schedule_checks', 'ref', '本次检测到的上游版本'),
    ('upstream_workflow_schedule_checks', 'run_id', '由本次检查启动或匹配到的运行');

CREATE TABLE IF NOT EXISTS upstream_workflow_notification_diagnostics (
    delivery_id TEXT PRIMARY KEY REFERENCES upstream_workflow_notification_deliveries(id) ON DELETE CASCADE,
    result_code TEXT NOT NULL
);
INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_notification_diagnostics', '', '每条自动通知最近一次尝试的标准化投递原因。'),
    ('upstream_workflow_notification_diagnostics', 'delivery_id', '自动通知投递标识'),
    ('upstream_workflow_notification_diagnostics', 'result_code', '平台分类结果，不包含第三方响应或凭证');

CREATE TABLE IF NOT EXISTS upstream_workflow_schedule_retries (
    id TEXT PRIMARY KEY REFERENCES upstream_workflow_schedule_checks(id) ON DELETE CASCADE,
    retry_of TEXT NOT NULL UNIQUE REFERENCES upstream_workflow_schedule_checks(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS upstream_schedule_backoff (
    check_id TEXT PRIMARY KEY REFERENCES upstream_workflow_schedule_checks(id) ON DELETE CASCADE,
    due_at INTEGER NOT NULL,
    attempt INTEGER NOT NULL CHECK(attempt BETWEEN 1 AND 5),
    revision TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_upstream_schedule_backoff_due ON upstream_schedule_backoff(due_at);
CREATE INDEX IF NOT EXISTS idx_upstream_check_monitor ON upstream_workflow_schedule_checks(checked_at DESC);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_schedule_backoff', '', '上游查询临时失败后尚未领取的自动补查。'),
    ('upstream_schedule_backoff', 'check_id', '失败检查标识'),
    ('upstream_schedule_backoff', 'due_at', '最早补查的 Unix 毫秒时间'),
    ('upstream_schedule_backoff', 'attempt', '本轮自动补查次数，从 1 开始'),
    ('upstream_schedule_backoff', 'revision', '失败时的流水线修订');

CREATE TABLE IF NOT EXISTS upstream_workflow_notification_retries (
    delivery_id TEXT PRIMARY KEY REFERENCES upstream_workflow_notification_deliveries(id) ON DELETE CASCADE,
    attempt_limit INTEGER NOT NULL CHECK (attempt_limit > 0)
);

CREATE INDEX IF NOT EXISTS idx_workflow_run_monitor ON upstream_workflow_runs(created_at DESC, id);

INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_schedule_retries', '', '补查与历史失败触发记录的关系。'),
    ('upstream_workflow_schedule_retries', 'id', '新补查记录'),
    ('upstream_workflow_schedule_retries', 'retry_of', '被补查的失败记录，同一记录只能领取一次'),
    ('upstream_workflow_notification_retries', '', '通知管理员重发时允许领取的累计次数上限。'),
    ('upstream_workflow_notification_retries', 'delivery_id', '投递标识'),
    ('upstream_workflow_notification_retries', 'attempt_limit', '包括手动重发在内的累计尝试次数上限');

-- 每次领取时固定工作端排队耗时，避免重试覆盖历史。
CREATE TABLE IF NOT EXISTS spk_build_attempt_claims (
    attempt_id TEXT PRIMARY KEY,
    task_id TEXT NOT NULL REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    claimed_at INTEGER NOT NULL,
    queue_millis INTEGER NOT NULL CHECK (queue_millis >= 0)
);

INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_attempt_claims', '', '构建尝试实际领取时间及本次排队耗时。'),
    ('spk_build_attempt_claims', 'attempt_id', '与构建阶段记录一致的尝试标识'),
    ('spk_build_attempt_claims', 'task_id', '所属构建任务'),
    ('spk_build_attempt_claims', 'claimed_at', '本地或 HTTP Worker 领取的毫秒时间戳'),
    ('spk_build_attempt_claims', 'queue_millis', '本次入队到领取的实际毫秒数');

-- 仅由支持执行许可的 HTTP Worker 在领取时创建，旧尝试缺行不能证明尚未执行。
CREATE TABLE IF NOT EXISTS spk_build_execution_permits (
    attempt_id TEXT PRIMARY KEY REFERENCES spk_build_attempt_claims(attempt_id) ON DELETE CASCADE,
    granted_at INTEGER CHECK (granted_at IS NULL OR granted_at >= 0)
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_execution_permits', '', '构建尝试的执行许可，失联时仅允许未放行的尝试进入补试判断。'),
    ('spk_build_execution_permits', 'attempt_id', '同一次领取生成的构建尝试标识'),
    ('spk_build_execution_permits', 'granted_at', '平台放行时间（Unix 毫秒），空值表示本次领取尚未获准执行');

CREATE TABLE IF NOT EXISTS spk_upload_failures (
    id TEXT PRIMARY KEY,
    file_name TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    error_code TEXT NOT NULL,
    reason TEXT NOT NULL,
    actor TEXT NOT NULL,
    occurred_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_spk_upload_failures_recent ON spk_upload_failures(occurred_at DESC, id);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_upload_failures', '', '后台安装包上传失败的历史，不保存文件正文。'),
    ('spk_upload_failures', 'id', '单次失败尝试标识'),
    ('spk_upload_failures', 'file_name', '去除路径和控制字符后的文件名'),
    ('spk_upload_failures', 'size_bytes', '提交文件的字节数'),
    ('spk_upload_failures', 'error_code', '平台错误码'),
    ('spk_upload_failures', 'reason', '可公开给管理员的错误说明'),
    ('spk_upload_failures', 'actor', '操作账号'),
    ('spk_upload_failures', 'occurred_at', '失败时间的 Unix 毫秒数');

-- 独立保存撤销请求，兼容既有的运行状态约束。
CREATE TABLE IF NOT EXISTS upstream_workflow_cancellations (
    run_id TEXT PRIMARY KEY REFERENCES upstream_workflow_runs(id) ON DELETE CASCADE,
    root_id TEXT NOT NULL,
    actor TEXT NOT NULL,
    requested_at INTEGER NOT NULL,
    completed_at INTEGER,
    retry_at INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_workflow_cancellations_due
    ON upstream_workflow_cancellations(completed_at, retry_at, root_id, requested_at);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_cancellations', '', '管理员请求终止当前运行及其活动子流程。'),
    ('upstream_workflow_cancellations', 'run_id', '被终止的运行'),
    ('upstream_workflow_cancellations', 'root_id', '发起取消的根运行'),
    ('upstream_workflow_cancellations', 'actor', '发起请求的账号'),
    ('upstream_workflow_cancellations', 'requested_at', '受理时间'),
    ('upstream_workflow_cancellations', 'completed_at', '关闭运行的时间，空值表示仍在处理中'),
    ('upstream_workflow_cancellations', 'retry_at', '再次检查 Worker 是否已退出的时间');

CREATE TABLE IF NOT EXISTS platform_git_fetch_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    timeout_seconds INTEGER NOT NULL CHECK (timeout_seconds BETWEEN 1 AND 900),
    low_speed_seconds INTEGER NOT NULL CHECK (low_speed_seconds BETWEEN 1 AND timeout_seconds),
    max_attempts INTEGER NOT NULL CHECK (max_attempts BETWEEN 1 AND 5),
    archive_fallback INTEGER NOT NULL CHECK (archive_fallback IN (0, 1)),
    archive_timeout_seconds INTEGER NOT NULL CHECK (archive_timeout_seconds BETWEEN 1 AND 900),
    CHECK (archive_fallback = 0 OR timeout_seconds + archive_timeout_seconds <= 1020)
);
INSERT OR IGNORE INTO platform_git_fetch_settings
    (id, timeout_seconds, low_speed_seconds, max_attempts, archive_fallback, archive_timeout_seconds)
VALUES (1, 600, 90, 3, 1, 420);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('platform_git_fetch_settings', '', '全平台源码拉取策略'),
    ('platform_git_fetch_settings', 'id', '唯一配置行'),
    ('platform_git_fetch_settings', 'timeout_seconds', 'Git 拉取共享时限，单位秒'),
    ('platform_git_fetch_settings', 'low_speed_seconds', '低速传输等待秒数'),
    ('platform_git_fetch_settings', 'max_attempts', '公开直连的最大尝试次数'),
    ('platform_git_fetch_settings', 'archive_fallback', '是否允许回退到官方归档'),
    ('platform_git_fetch_settings', 'archive_timeout_seconds', '归档下载和校验的总秒数');

-- 旧库首次启动时不写入全局行，继续继承原有 Git 超时与回退配置。
CREATE TABLE IF NOT EXISTS platform_resource_fetch_settings (
    id INTEGER PRIMARY KEY,
    project_id TEXT REFERENCES upstream_projects(id) ON DELETE CASCADE,
    node_id TEXT NOT NULL DEFAULT '',
    settings_json TEXT NOT NULL CHECK (json_valid(settings_json) AND json_type(settings_json) = 'object'),
    CHECK (project_id IS NOT NULL OR node_id = '')
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_resource_fetch_scope
    ON platform_resource_fetch_settings(coalesce(project_id, ''), node_id);
CREATE INDEX IF NOT EXISTS idx_resource_fetch_project
    ON platform_resource_fetch_settings(project_id, node_id);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('platform_resource_fetch_settings', '', '平台、项目与流水线节点的资源拉取策略'),
    ('platform_resource_fetch_settings', 'id', '策略行标识'),
    ('platform_resource_fetch_settings', 'project_id', '所属项目，空值表示全局策略'),
    ('platform_resource_fetch_settings', 'node_id', '流水线节点，空字符串表示全局或项目策略'),
    ('platform_resource_fetch_settings', 'settings_json', '本级覆盖字段，未指定的字段继承上级');

CREATE TABLE IF NOT EXISTS platform_automation_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    settings TEXT NOT NULL CHECK (json_valid(settings))
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('platform_automation_settings', '', '平台自动化策略与构建环境'),
    ('platform_automation_settings', 'id', '唯一配置行'),
    ('platform_automation_settings', 'settings', '队列、重试、发布保护和镜像预设');

CREATE TABLE IF NOT EXISTS platform_policy_revisions (
    revision INTEGER PRIMARY KEY,
    settings TEXT NOT NULL CHECK (json_valid(settings)),
    saved_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('platform_policy_revisions', '', '不可变的平台策略修订'),
    ('platform_policy_revisions', 'revision', '递增策略编号'),
    ('platform_policy_revisions', 'settings', '策略快照，不存储密钥'),
    ('platform_policy_revisions', 'saved_at', '保存时间');

CREATE TABLE IF NOT EXISTS upstream_workflow_members (
    workflow_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE RESTRICT,
    CHECK (workflow_id <> project_id)
);
CREATE INDEX IF NOT EXISTS upstream_workflow_project ON upstream_workflow_members(project_id);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('upstream_workflow_members', '', '同一软件下的独立工作区流水线'),
    ('upstream_workflow_members', 'workflow_id', '保留原工作区标识及独立调度和历史'),
    ('upstream_workflow_members', 'project_id', '所属软件的默认项目标识');

CREATE TABLE IF NOT EXISTS spk_attempt_policy (
    attempt_id TEXT PRIMARY KEY REFERENCES spk_build_attempt_claims(attempt_id) ON DELETE CASCADE,
    worker_name TEXT NOT NULL,
    policy_revision INTEGER NOT NULL,
    build_seconds INTEGER NOT NULL,
    hard_until INTEGER NOT NULL,
    git_policy TEXT NOT NULL CHECK (json_valid(git_policy))
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_attempt_policy', '', '构建尝试领取时固定的配置'),
    ('spk_attempt_policy', 'attempt_id', '内部尝试标识'),
    ('spk_attempt_policy', 'worker_name', '领取节点账号'),
    ('spk_attempt_policy', 'policy_revision', '自动化策略修订，零表示部署初始值'),
    ('spk_attempt_policy', 'build_seconds', '实际构建时限秒数'),
    ('spk_attempt_policy', 'hard_until', '含准备与交付的硬截止时间戳（毫秒）'),
    ('spk_attempt_policy', 'git_policy', '不含凭证的 Git 拉取策略快照');

-- 管理员登记的锁文件下载镜像。普通归档仍受部署白名单限制。
CREATE TABLE IF NOT EXISTS platform_dependency_mirrors (
    origin TEXT PRIMARY KEY NOT NULL, -- 规范化的 HTTPS 源站
    ciphertext TEXT, -- 按目标独立加密的访问令牌，匿名时为空
    version TEXT NOT NULL, -- 更新标识，拒绝并发覆盖和旧表单
    operator TEXT NOT NULL, -- 最近一次操作的管理员
    updated_at INTEGER NOT NULL -- 更新时间，毫秒时间戳
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('platform_dependency_mirrors', '', '管理员批准的锁文件镜像'),
    ('platform_dependency_mirrors', 'origin', '镜像来源地址'),
    ('platform_dependency_mirrors', 'version', '并发控制版本标识'),
    ('platform_dependency_mirrors', 'ciphertext', '绑定来源的令牌密文'),
    ('platform_dependency_mirrors', 'operator', '最近更新的管理员'),
    ('platform_dependency_mirrors', 'updated_at', '更新时间戳（毫秒）');

CREATE TABLE IF NOT EXISTS platform_policy_authors (
    revision INTEGER PRIMARY KEY REFERENCES platform_policy_revisions(revision) ON DELETE CASCADE,
    operator TEXT NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('platform_policy_authors', '', '平台运行策略修订的操作人'),
    ('platform_policy_authors', 'revision', '与对应策略修订一一关联'),
    ('platform_policy_authors', 'operator', '提交新策略修订的管理员账号');

CREATE TABLE IF NOT EXISTS spk_branch_versions (
    package_id TEXT NOT NULL,
    base TEXT NOT NULL,
    revision INTEGER NOT NULL,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    workflow_revision TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    PRIMARY KEY (package_id, base, revision),
    UNIQUE (project_id, workflow_revision, commit_sha, package_id, base)
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_branch_versions', '', '分支或标签流水线按基础版本和提交分配的 SPK 修订号'),
    ('spk_branch_versions', 'package_id', '套件标识'),
    ('spk_branch_versions', 'base', '基础版本'),
    ('spk_branch_versions', 'revision', '已分配的数字修订号'),
    ('spk_branch_versions', 'project_id', '所属上游项目'),
    ('spk_branch_versions', 'workflow_revision', '冻结的流水线修订'),
    ('spk_branch_versions', 'commit_sha', '本次固定的源码提交');

-- 仅保存带 -r 的标签预约。旧表未记录标签修订号，保留原有预约并参与后续编号。
CREATE TABLE IF NOT EXISTS spk_tag_versions (
    package_id TEXT NOT NULL,
    base TEXT NOT NULL,
    revision INTEGER NOT NULL,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    workflow_revision TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    tag_revision INTEGER NOT NULL CHECK (tag_revision BETWEEN 1 AND 999999999),
    PRIMARY KEY (package_id, base, revision),
    UNIQUE (project_id, workflow_revision, commit_sha, package_id, base, tag_revision)
);

INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_tag_versions', '', '按提交和上游修订号冻结的套件版本预约'),
    ('spk_tag_versions', 'package_id', '套件标识'),
    ('spk_tag_versions', 'base', '套件基础版本'),
    ('spk_tag_versions', 'revision', '实际分配的套件修订号'),
    ('spk_tag_versions', 'project_id', '所属上游项目'),
    ('spk_tag_versions', 'workflow_revision', '冻结的流水线修订'),
    ('spk_tag_versions', 'commit_sha', '本次固定的源码提交'),
    ('spk_tag_versions', 'tag_revision', '上游标签中的数字修订号');

CREATE TABLE IF NOT EXISTS spk_build_log_metrics (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    hits INTEGER NOT NULL,
    total INTEGER NOT NULL,
    category TEXT
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_log_metrics', '', '构建任务最后一次上报的 BuildKit 预览计数和失败线索'),
    ('spk_build_log_metrics', 'task_id', '构建任务标识'),
    ('spk_build_log_metrics', 'hits', '预览中缓存命中的步骤数'),
    ('spk_build_log_metrics', 'total', '预览中已完成和命中缓存的步骤总数'),
    ('spk_build_log_metrics', 'category', '失败预览中识别的固定诊断类别');

-- 打包编辑器的 INFO 参数字典。启动时只补充缺少的字段，保留已维护的说明和顺序。
CREATE TABLE IF NOT EXISTS spk_build_info_parameters (
    parameter_key TEXT PRIMARY KEY NOT NULL,
    label TEXT NOT NULL,
    description TEXT NOT NULL,
    example TEXT NOT NULL,
    category TEXT NOT NULL,
    sort_order INTEGER NOT NULL
);
INSERT INTO spk_build_info_parameters (parameter_key, label, description, example, category, sort_order) VALUES
    ('package', '套件 ID', 'DSM 用它识别已安装的套件。原位升级请保留原 ID 和大小写。只改展示名称请用 displayname。', 'ExampleService', '基础信息', 110),
    ('version', '套件版本', '升级时新版本应高于已安装版本。同一应用版本重新打包时可递增末尾的修订号。', '1.0.0-1', '基础信息', 120),
    ('arch', '处理器架构', '决定哪些机型能安装。核对包内程序和依赖的架构，多项用空格分隔。', 'x86_64', '基础信息', 130),
    ('os_min_ver', '最低 DSM 版本', '低于这个版本的设备无法安装。版本号要带构建号，按实测兼容的最低版本填写。', '7.4-90080', '基础信息', 140),
    ('os_max_ver', '最高 DSM 版本', '限制可安装的 DSM 版本上限。没有确认上限时可省略，以免更新 DSM 后看不到套件。', '7.4-90080', '基础信息', 150),
    ('changelog', '更新日志', '群晖套件中心展示的本次更新内容。自动模式每次读取本次发行说明，缺少正文时生成版本简述。手动模式固定复用此值，选择「AI 中文摘要 + 自定义说明」时会追加此值。', '升级沿用原配置和端口。', '基础信息', 160),
    ('displayname', '显示名称', '套件中心向用户展示的名称。修改它不会改变套件 ID。', 'ExampleService', '署名与展示', 210),
    ('description', '默认简介', '没有适用的本地化简介时显示。平台在此项留空时会沿用简体中文简介。', 'Personal media library manager.', '署名与展示', 220),
    ('description_chs', '简体中文简介', '简体中文用户在套件中心看到的介绍。此项和默认简介至少填写一项。', '用于管理个人媒体库。', '署名与展示', 230),
    ('maintainer', '开发者', '套件中心显示的开发者名称。独立打包节点留空时沿用项目设置。', 'Example Team', '署名与展示', 240),
    ('maintainer_url', '开发者主页', '开发者名称对应的公开链接。使用完整网址，避免填写带令牌的地址。', 'https://example.org/project', '署名与展示', 250),
    ('distributor', '发布者', '负责打包和发布的人员或组织。独立打包节点留空时沿用项目或平台设置。', 'Example Packages', '署名与展示', 260),
    ('distributor_url', '发布者主页', '平台保存修订时按公开地址和套件 ID 自动生成，手动填写的值会被覆盖。', 'https://example.org/?package=ExampleService', '署名与展示', 270),
    ('thirdparty', '第三方套件', '第三方开发的套件通常填 yes。此字段不授予签名或信任权限。', 'yes', '署名与展示', 280),
    ('adminprotocol', '入口协议', '套件中心打开网页时使用的协议。选择 https 前确认服务已经提供 HTTPS。', 'http', '桌面与端口', 310),
    ('adminport', '入口端口', 'DSM 用它生成打开链接，默认会检查端口占用。修改这里不会改变应用监听端口。若沿用 ui/config 入口，请先核对旧包是否声明了此项。', '8080', '桌面与端口', 320),
    ('adminurl', '入口页面路径', '填写端口后的相对路径，不含域名或协议。打开首页时可留空。', 'login', '桌面与端口', 330),
    ('checkport', '端口检查', '默认检查 adminport 是否已被监听或保留。遇到冲突先确认占用进程，关闭检查无法释放端口。', 'yes', '桌面与端口', 340),
    ('dsmuidir', 'DSM 入口目录', '指向 package.tgz 中的桌面入口目录。填 ui 时应随包提供 ui/config 和图标，仅改此处不会移动文件。', 'ui', '桌面与端口', 350),
    ('dsmappname', 'DSM 应用标识', '与入口目录下 config 中的应用标识保持一致。升级时沿用原值，避免桌面快捷方式失效。', 'SYNO.SDS.ExampleService.Application', '桌面与端口', 360),
    ('reloadui', '界面刷新标志', '部分旧包用它请求刷新 DSM 界面，具体行为取决于系统版本。沿用旧包时可保留原值。', 'yes', '桌面与端口', 370),
    ('install_dep_packages', '安装依赖', '填写需要预先安装的套件 ID，用冒号分隔，可附版本条件。移除前确认程序仍能启动。', 'Node.js_v22:python314:ffmpeg8>=8.1.2-3', '依赖与启停', 410),
    ('sspks_recommend_packages', '推荐套件', 'SSPKS 只提示可选依赖，缺少推荐项不阻止发布。用冒号分隔，可附版本条件。', 'MediaTools>=3.1:Indexer', '依赖与启停', 415),
    ('install_conflict_packages', '冲突套件', '命中列表中的套件及版本时，DSM 可能阻止安装。多项用冒号分隔。', 'ExampleServer:ExampleTools', '依赖与启停', 420),
    ('startable', '启停标志（旧版）', '旧版 DSM 用它控制能否手动启停。新配方可参考 ctl_stop，实际启停仍依赖 start-stop-status 脚本。', 'yes', '依赖与启停', 430),
    ('ctl_stop', '允许手动停止', '设为 no 会限制用户在套件中心手动停止服务。更改前确认维护时如何停服。', 'yes', '依赖与启停', 440)
ON CONFLICT (parameter_key) DO NOTHING;

-- 只更新旧版内置说明，保留管理员自行维护的内容。
UPDATE spk_build_info_parameters SET description = '群晖套件中心展示的本次更新内容。自动模式每次读取本次发行说明，缺少正文时生成版本简述。手动模式固定复用此值，选择「AI 中文摘要 + 自定义说明」时会追加此值。'
WHERE parameter_key = 'changelog' AND description = '群晖套件中心展示的本次更新内容。在「生成 SPK」节点可选择手动或自动。自动模式取不到版本说明时保留此值，选择摘要加自定义说明时会将此值追加到摘要后。';

INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_info_parameters', '', '组包时展示的 INFO 参数字典'),
    ('spk_build_info_parameters', 'parameter_key', 'INFO 字段名，区分大小写'),
    ('spk_build_info_parameters', 'label', '字段中文名称'),
    ('spk_build_info_parameters', 'description', '字段含义和填写说明'),
    ('spk_build_info_parameters', 'example', '字段示例值，不含引号'),
    ('spk_build_info_parameters', 'category', '编辑器分组名称'),
    ('spk_build_info_parameters', 'sort_order', '展示顺序，数值小的排在前面');

-- 兼容旧版单例策略。新部署不再生成全局策略。
CREATE TABLE IF NOT EXISTS spk_repository_retention (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
    keep_history INTEGER NOT NULL DEFAULT 2 CHECK (keep_history BETWEEN 0 AND 100),
    minimum_age_days INTEGER NOT NULL DEFAULT 0 CHECK (minimum_age_days BETWEEN 0 AND 3650),
    daily_time TEXT NOT NULL DEFAULT '03:00',
    revision INTEGER NOT NULL DEFAULT 0,
    updated_by TEXT,
    next_run_at INTEGER,
    last_run_at TEXT,
    last_deleted INTEGER NOT NULL DEFAULT 0,
    last_failed INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_spk_artifacts_sha256 ON spk_artifacts(sha256);

INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_repository_retention', '', '公开安装包的历史版本保留策略与最近一次自动清理结果。'),
    ('spk_repository_retention', 'id', '全局唯一策略，固定为 1'),
    ('spk_repository_retention', 'enabled', '管理员显式启用每日清理，默认关闭'),
    ('spk_repository_retention', 'keep_history', '每个兼容目标在最新版之外保留的历史版本数'),
    ('spk_repository_retention', 'minimum_age_days', '从最后一次发布起算的最短保护天数'),
    ('spk_repository_retention', 'daily_time', '每日执行时间，使用北京时间'),
    ('spk_repository_retention', 'revision', '策略修订号，用于阻止旧任务继续清理'),
    ('spk_repository_retention', 'updated_by', '最后修改策略的管理员账号'),
    ('spk_repository_retention', 'next_run_at', '下一次清理的 Unix 毫秒数，停用时为空'),
    ('spk_repository_retention', 'last_run_at', '最近一次完成的清理任务的开始时间（UTC）'),
    ('spk_repository_retention', 'last_deleted', '最近一次成功清理的安装包数'),
    ('spk_repository_retention', 'last_failed', '最近一次未能完成的清理数');

-- 每个套件独立设置清理规则和调度。尚未保存策略的套件按默认关闭处理。
CREATE TABLE IF NOT EXISTS spk_package_retention (
    package_id TEXT PRIMARY KEY NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
    keep_history INTEGER NOT NULL DEFAULT 2 CHECK (keep_history BETWEEN 0 AND 100),
    minimum_age_days INTEGER NOT NULL DEFAULT 0 CHECK (minimum_age_days BETWEEN 0 AND 3650),
    daily_time TEXT NOT NULL DEFAULT '03:00',
    revision INTEGER NOT NULL DEFAULT 0,
    updated_by TEXT,
    next_run_at INTEGER,
    last_run_at TEXT,
    last_deleted INTEGER NOT NULL DEFAULT 0,
    last_failed INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_spk_package_retention_due ON spk_package_retention(enabled, next_run_at);

-- 仅迁移升级当时仍存在的套件。旧全库执行结果留存旧表，不计为各套件的执行结果。
INSERT INTO spk_package_retention
    (package_id, enabled, keep_history, minimum_age_days, daily_time, revision, updated_by, next_run_at)
SELECT DISTINCT a.package_id, r.enabled, r.keep_history, r.minimum_age_days, r.daily_time,
    r.revision, r.updated_by, r.next_run_at
FROM spk_repository_retention r JOIN spk_artifacts a ON a.state NOT IN ('PURGED', 'DELETING')
WHERE r.id = 1 AND r.revision >= 0
ON CONFLICT(package_id) DO NOTHING;
-- -1 标记旧策略已迁移，旧版程序也不会继续执行原来的全库计划。
UPDATE spk_repository_retention SET enabled = 0, next_run_at = NULL, revision = -1
WHERE id = 1 AND revision >= 0;

INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_package_retention', '', '套件独立的公开版本保留策略及最近清理结果。'),
    ('spk_package_retention', 'package_id', '按 SPK INFO 中的套件标识区分策略'),
    ('spk_package_retention', 'enabled', '该套件是否启用每日清理'),
    ('spk_package_retention', 'keep_history', '每个兼容目标在最新版之外保留的历史版本数'),
    ('spk_package_retention', 'minimum_age_days', '从最后一次发布起算的最短保护天数'),
    ('spk_package_retention', 'daily_time', '每日执行时间，使用北京时间'),
    ('spk_package_retention', 'revision', '本套件的策略修订号'),
    ('spk_package_retention', 'updated_by', '最后修改策略的管理员账号'),
    ('spk_package_retention', 'next_run_at', '下次调度时刻的 Unix 毫秒数，停用时为空'),
    ('spk_package_retention', 'last_run_at', '上次已完成清理的开始时间（UTC）'),
    ('spk_package_retention', 'last_deleted', '上次清理成功的安装包数'),
    ('spk_package_retention', 'last_failed', '上次清理失败的安装包数');

-- 显式加入群晖实时目录的第三方源。仅保存规则，不保存远程条目和文件。
CREATE TABLE IF NOT EXISTS spk_external_feeds (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    enabled INTEGER NOT NULL CHECK (enabled IN (0,1)),
    priority INTEGER NOT NULL CHECK (priority BETWEEN 1 AND 999),
    allow_ids TEXT NOT NULL,
    deny_ids TEXT NOT NULL,
    fallback INTEGER NOT NULL CHECK (fallback IN (0,1)),
    revision TEXT NOT NULL
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_external_feeds', '', '供群晖按请求实时合并的第三方公开目录。'),
    ('spk_external_feeds', 'source_id', '已保存的第三方套件源'),
    ('spk_external_feeds', 'enabled', '是否加入实时目录'),
    ('spk_external_feeds', 'priority', '同一套件的来源优先级，数值小的优先'),
    ('spk_external_feeds', 'allow_ids', '允许的套件 ID，每行一项，空值表示全部'),
    ('spk_external_feeds', 'deny_ids', '排除的套件 ID，每行一项，优先于允许列表'),
    ('spk_external_feeds', 'fallback', '临时不可用时是否回退到最近一次有效目录'),
    ('spk_external_feeds', 'revision', '隔离规则变更前后的并发请求和备用目录');

CREATE TABLE IF NOT EXISTS spk_build_upgrade_cleanup (
    revision_id TEXT PRIMARY KEY REFERENCES spk_build_pipeline_revisions(id) ON DELETE CASCADE,
    enabled INTEGER NOT NULL CHECK (enabled IN (0, 1))
);

CREATE TABLE IF NOT EXISTS spk_external_feed_adapters (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_feeds(source_id) ON DELETE CASCADE,
    adapter_json TEXT
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_upgrade_cleanup', '', '升级后清理本套件生成的备份'),
    ('spk_build_upgrade_cleanup', 'revision_id', '组包修订标识'),
    ('spk_build_upgrade_cleanup', 'enabled', '新版本启动检查成功后清理'),
    ('spk_external_feed_adapters', '', '第三方公开目录请求和字段映射'),
    ('spk_external_feed_adapters', 'source_id', '实时聚合源标识'),
    ('spk_external_feed_adapters', 'adapter_json', '公开请求参数和解析规则，空值按标准 DSM 目录读取');

CREATE TABLE IF NOT EXISTS spk_build_upgrade_rules (
    revision_id TEXT PRIMARY KEY REFERENCES spk_build_pipeline_revisions(id) ON DELETE CASCADE,
    rules_json TEXT NOT NULL CHECK (json_valid(rules_json) AND json_type(rules_json) = 'object')
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_upgrade_rules', '', '组包修订附加升级规则'),
    ('spk_build_upgrade_rules', 'revision_id', '组包修订标识'),
    ('spk_build_upgrade_rules', 'rules_json', '预检、就绪检查和脚本副本约束');

CREATE TABLE IF NOT EXISTS spk_build_upgrade_policies (
    revision_id TEXT PRIMARY KEY REFERENCES spk_build_pipeline_revisions(id) ON DELETE CASCADE,
    paths TEXT NOT NULL,
    health_port INTEGER,
    health_path TEXT
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_upgrade_policies', '', '套件升级快照和就绪检查规则'),
    ('spk_build_upgrade_policies', 'revision_id', '组包修订标识'),
    ('spk_build_upgrade_policies', 'paths', '换行分隔的数据目录相对路径'),
    ('spk_build_upgrade_policies', 'health_port', '可选的本机 HTTP 端口'),
    ('spk_build_upgrade_policies', 'health_path', '可选的本机 HTTP 路径');

-- 来源只追加。仅新建制品时的第一条证据具有发布资格，重复上传不能改写它。
CREATE TABLE IF NOT EXISTS spk_artifact_origins (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    initial INTEGER NOT NULL CHECK (initial IN (0, 1)),
    kind TEXT NOT NULL CHECK (kind IN ('MANUAL', 'BUILD', 'UPSTREAM', 'EXTERNAL')),
    trigger_kind TEXT NOT NULL,
    project_id TEXT,
    revision TEXT,
    run_id TEXT,
    task_id TEXT,
    build_revision_id TEXT,
    source_ref TEXT,
    recorded_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_spk_origin_initial ON spk_artifact_origins(artifact_id) WHERE initial=1;
CREATE INDEX IF NOT EXISTS idx_spk_origin_history ON spk_artifact_origins(artifact_id, initial DESC, id DESC);

CREATE TABLE IF NOT EXISTS spk_source_policies (
    version INTEGER PRIMARY KEY,
    policy_json TEXT NOT NULL,
    changed_by TEXT NOT NULL,
    changed_at INTEGER NOT NULL
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_artifact_origins', '', '安装包入库来源，保留首次和重复提交的证据'),
    ('spk_artifact_origins', 'id', '来源记录顺序'),
    ('spk_artifact_origins', 'artifact_id', '安装包标识'),
    ('spk_artifact_origins', 'initial', '是否首次创建制品'),
    ('spk_artifact_origins', 'kind', '由入库路径确定的来源类型'),
    ('spk_artifact_origins', 'trigger_kind', '手动、定时或其他触发方式'),
    ('spk_artifact_origins', 'project_id', '项目快照标识'),
    ('spk_artifact_origins', 'revision', '流水线修订快照标识'),
    ('spk_artifact_origins', 'run_id', '实际运行标识'),
    ('spk_artifact_origins', 'task_id', '回传的构建任务标识'),
    ('spk_artifact_origins', 'build_revision_id', '首次入库时任务锁定的组包修订'),
    ('spk_artifact_origins', 'source_ref', '提交、附件、来源主机或上传人'),
    ('spk_artifact_origins', 'recorded_at', '提交时间，毫秒时间戳'),
    ('spk_source_policies', '', '安装包来源策略及修订记录'),
    ('spk_source_policies', 'version', '递增版本号'),
    ('spk_source_policies', 'policy_json', '平台开关、项目和套件范围及允许的来源'),
    ('spk_source_policies', 'changed_by', '修改人'),
    ('spk_source_policies', 'changed_at', '修改时间，毫秒时间戳');

-- 设备凭证仅保存密文，指纹绑定到设备，主、备用连接共用。
CREATE TABLE IF NOT EXISTS spk_devices (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    environment TEXT NOT NULL CHECK (environment IN ('PRODUCTION','TEST')),
    group_name TEXT NOT NULL,
    host TEXT NOT NULL,
    fallback_host TEXT NOT NULL,
    port INTEGER NOT NULL,
    username TEXT NOT NULL,
    auth_type TEXT NOT NULL CHECK (auth_type IN ('PASSWORD','PRIVATE_KEY')),
    timeout_seconds INTEGER NOT NULL,
    enabled INTEGER NOT NULL,
    sync_minutes INTEGER NOT NULL,
    ciphertext TEXT,
    fingerprint TEXT,
    last_sync_at INTEGER,
    last_attempt_at INTEGER,
    error TEXT,
    connected_host TEXT,
    elapsed_ms INTEGER,
    snapshot_json TEXT,
    revision INTEGER NOT NULL
);

INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_devices', '', '群晖设备与最近一次完整的只读快照'),
    ('spk_devices', 'id', '设备唯一标识'),
    ('spk_devices', 'name', '设备显示名称'),
    ('spk_devices', 'environment', '生产或测试环境'),
    ('spk_devices', 'group_name', '设备组名称'),
    ('spk_devices', 'host', '首选连接主机'),
    ('spk_devices', 'fallback_host', '备用连接主机'),
    ('spk_devices', 'port', 'SSH 端口'),
    ('spk_devices', 'username', 'SSH 登录账号'),
    ('spk_devices', 'auth_type', 'SSH 密码或私钥认证方式'),
    ('spk_devices', 'timeout_seconds', '连接或采集时限，单位为秒'),
    ('spk_devices', 'enabled', '是否启用设备'),
    ('spk_devices', 'sync_minutes', '自动同步间隔分钟数，零表示手动'),
    ('spk_devices', 'ciphertext', '当前设备的凭证密文'),
    ('spk_devices', 'fingerprint', '核对过的主机公钥指纹'),
    ('spk_devices', 'last_sync_at', '上次成功同步的毫秒时间戳'),
    ('spk_devices', 'last_attempt_at', '最近一次尝试同步的毫秒时间戳'),
    ('spk_devices', 'error', '上次同步的脱敏错误提示'),
    ('spk_devices', 'connected_host', '最近一次成功连接使用的主机'),
    ('spk_devices', 'elapsed_ms', '最近一次同步的耗时毫秒数'),
    ('spk_devices', 'snapshot_json', '已采集的设备及套件快照'),
    ('spk_devices', 'revision', '设备记录写入修订号');

-- 只保留设备预检结果。设备删除时报告一起删除。
CREATE TABLE IF NOT EXISTS spk_device_preflights (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id TEXT NOT NULL REFERENCES spk_devices(id) ON DELETE CASCADE,
    report_json TEXT NOT NULL CHECK(json_valid(report_json))
);
CREATE INDEX IF NOT EXISTS spk_device_preflights_recent ON spk_device_preflights(device_id,id);

INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_device_preflights','','设备安装与升级预检报告'),
    ('spk_device_preflights','id','预检流水号'),
    ('spk_device_preflights','device_id','设备记录标识'),
    ('spk_device_preflights','report_json','绑定快照、制品摘要与组包修订的预检结果');

CREATE TABLE IF NOT EXISTS spk_terminal_audit (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    target TEXT NOT NULL,
    environment TEXT NOT NULL,
    actor TEXT NOT NULL,
    started_at INTEGER NOT NULL,
    ended_at INTEGER,
    outcome TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS spk_terminal_audit_recent ON spk_terminal_audit(device_id, started_at);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_terminal_audit','','SSH 交互授权和终止记录，不记录终端内容'),
    ('spk_terminal_audit','id','审计事件标识，独立于终端连接标识'),
    ('spk_terminal_audit','device_id','原设备标识'),
    ('spk_terminal_audit','target','连接的设备及账号'),
    ('spk_terminal_audit','environment','打开会话时设备环境'),
    ('spk_terminal_audit','actor','工作台操作人'),
    ('spk_terminal_audit','started_at','本次授权时间戳'),
    ('spk_terminal_audit','ended_at','会话关闭时间戳'),
    ('spk_terminal_audit','outcome','授权或终止结果');

-- 存量任务不迁移，未声明目标的旧队列继续通过 amd64 执行。
CREATE TABLE IF NOT EXISTS spk_build_targets (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    platform TEXT NOT NULL CHECK (platform IN ('linux/amd64', 'linux/arm64'))
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_build_targets','','任务入队时固定的运行目标'),
    ('spk_build_targets','task_id','构建任务标识'),
    ('spk_build_targets','platform','容器执行和产物目标平台');

CREATE TABLE IF NOT EXISTS spk_build_image_targets (
    preparation_id TEXT PRIMARY KEY REFERENCES spk_build_image_preparations(id) ON DELETE CASCADE,
    platform TEXT NOT NULL CHECK (platform IN ('linux/amd64', 'linux/arm64'))
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_build_image_targets','','镜像准备任务的运行目标'),
    ('spk_build_image_targets','preparation_id','镜像准备任务标识'),
    ('spk_build_image_targets','platform','镜像与执行节点应匹配的容器平台');

-- Agent 凭证和待采用快照独立保存，接收心跳不直接改变设备清单。
CREATE TABLE IF NOT EXISTS spk_device_agents (
    device_id TEXT PRIMARY KEY REFERENCES spk_devices(id) ON DELETE CASCADE,
    pair_digest TEXT,
    expires_at INTEGER,
    token_digest TEXT,
    paired_at INTEGER,
    rotated_at INTEGER,
    last_seen_at INTEGER,
    capabilities TEXT,
    snapshot_at INTEGER,
    snapshot_json TEXT,
    CHECK ((pair_digest IS NULL AND token_digest IS NOT NULL AND expires_at IS NULL)
        OR (pair_digest IS NOT NULL AND token_digest IS NULL AND expires_at IS NOT NULL))
);

INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_device_agents','','只读设备 Agent 身份及未采用的独立快照'),
    ('spk_device_agents','device_id','绑定的设备标识'),
    ('spk_device_agents','pair_digest','一次性配对码摘要'),
    ('spk_device_agents','expires_at','配对码到期毫秒时间戳'),
    ('spk_device_agents','token_digest','当前上报凭证摘要'),
    ('spk_device_agents','paired_at','首次配对时间戳'),
    ('spk_device_agents','rotated_at','最后一次凭证轮换时间戳'),
    ('spk_device_agents','last_seen_at','服务端收到最近心跳的时间戳'),
    ('spk_device_agents','capabilities','最近一次心跳声明的只读能力'),
    ('spk_device_agents','snapshot_at','最近一次完整采集的时间戳'),
    ('spk_device_agents','snapshot_json','采集协议解码后的只读设备快照');

-- 一个设备与套件组合最多保留一个限时验收地址。旧版 DS920+ 令牌保留原表。
CREATE TABLE IF NOT EXISTS spk_device_acceptance_sources (
    device_id TEXT NOT NULL REFERENCES spk_devices(id) ON DELETE CASCADE,
    package_id TEXT NOT NULL,
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    model TEXT NOT NULL,
    architecture TEXT NOT NULL,
    dsm_version TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    PRIMARY KEY(device_id, package_id)
);
CREATE INDEX IF NOT EXISTS spk_device_acceptance_protected ON spk_device_acceptance_sources(artifact_id, expires_at);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_device_acceptance_sources','','按设备和套件隔离的限时验收目录'),
    ('spk_device_acceptance_sources','device_id','设备记录标识'),
    ('spk_device_acceptance_sources','package_id','套件标识'),
    ('spk_device_acceptance_sources','artifact_id','当前选中的安装包记录标识'),
    ('spk_device_acceptance_sources','token_hash','随机访问令牌摘要'),
    ('spk_device_acceptance_sources','model','签发时设备的完整 DSM 机型标识'),
    ('spk_device_acceptance_sources','architecture','签发时设备芯片架构'),
    ('spk_device_acceptance_sources','dsm_version','签发时设备系统版本及构建号'),
    ('spk_device_acceptance_sources','expires_at','验收源失效时间，Unix 毫秒');

-- 保留登记时的快照。移除设备后仍能区分设备验收与旧版实机记录。
CREATE TABLE IF NOT EXISTS spk_runtime_check_targets (
    check_id TEXT PRIMARY KEY REFERENCES spk_runtime_checks(id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    model TEXT NOT NULL,
    architecture TEXT NOT NULL,
    sampled_at INTEGER NOT NULL,
    installed_version TEXT,
    package_status TEXT,
    channel TEXT NOT NULL CHECK (channel IN ('SSH','AGENT'))
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_runtime_check_targets','','人工实机验收绑定的设备采样证据'),
    ('spk_runtime_check_targets','check_id','实机验收记录标识'),
    ('spk_runtime_check_targets','device_id','采样时的设备标识，设备删除后保留'),
    ('spk_runtime_check_targets','model','采样时的 DSM 完整机型标识'),
    ('spk_runtime_check_targets','architecture','采样时的设备架构'),
    ('spk_runtime_check_targets','sampled_at','设备清单采样时间，Unix 毫秒'),
    ('spk_runtime_check_targets','installed_version','采样时已安装的套件版本，未安装时为空'),
    ('spk_runtime_check_targets','package_status','采样时套件运行状态，未安装时为空'),
    ('spk_runtime_check_targets','channel','采样通道 SSH 或 AGENT');

-- 独立于第三方源同步和下载入库。只复用已授权的公开聚合规则。
CREATE TABLE IF NOT EXISTS spk_feed_health (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_feeds(source_id) ON DELETE CASCADE,
    feed_revision TEXT NOT NULL,
    revision TEXT NOT NULL,
    model TEXT NOT NULL,
    interval_minutes INTEGER NOT NULL CHECK (interval_minutes = 0 OR interval_minutes BETWEEN 15 AND 10080),
    checked_at INTEGER,
    claim TEXT,
    claim_until INTEGER,
    report_json TEXT
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_feed_health','','已授权公开源的巡检配置和最近结果'),
    ('spk_feed_health','source_id','实时聚合来源标识'),
    ('spk_feed_health','feed_revision','绑定的聚合规则修订号'),
    ('spk_feed_health','revision','巡检配置修订号'),
    ('spk_feed_health','model','巡检目标 DSM 完整机型标识'),
    ('spk_feed_health','interval_minutes','巡检间隔分钟数，零表示仅手动'),
    ('spk_feed_health','checked_at','最近巡检完成时间，Unix 毫秒'),
    ('spk_feed_health','claim','正在执行的巡检标识'),
    ('spk_feed_health','claim_until','巡检占用截止时间，Unix 毫秒'),
    ('spk_feed_health','report_json','本地巡检结果、候选套件标识与待复核异常，不含访问地址');

-- 平台容量告警只针对配置的目录及上报的 Worker，零表示停用该阈值。
CREATE TABLE IF NOT EXISTS spk_storage_thresholds (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    volume_gib INTEGER NOT NULL CHECK (volume_gib BETWEEN 0 AND 1048576),
    worker_gib INTEGER NOT NULL CHECK (worker_gib BETWEEN 0 AND 1048576),
    revision INTEGER NOT NULL CHECK (revision > 0),
    updated_by TEXT NOT NULL
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_storage_thresholds','','存储和构建节点可用空间告警阈值'),
    ('spk_storage_thresholds','id','单例设置，固定为一'),
    ('spk_storage_thresholds','volume_gib','平台存储卷最低可用 GiB，零为关闭'),
    ('spk_storage_thresholds','worker_gib','构建节点工作区最低可用 GiB，零为关闭'),
    ('spk_storage_thresholds','revision','设置修订号，阻止覆盖他人更改'),
    ('spk_storage_thresholds','updated_by','最近保存设置的管理员');

-- 私有发布按设备和套件固定一份制品。仅存订阅凭据摘要与可回退的上一份摘要。
CREATE TABLE IF NOT EXISTS spk_release_subscriptions (
    device_id TEXT NOT NULL REFERENCES spk_devices(id) ON DELETE CASCADE,
    package_id TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    bound_group TEXT,
    model TEXT NOT NULL,
    architecture TEXT NOT NULL,
    channel TEXT NOT NULL CHECK(channel IN ('DEVELOPMENT','TEST','STABLE')),
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id),
    sha256 TEXT NOT NULL,
    previous_channel TEXT,
    previous_id TEXT REFERENCES spk_artifacts(id),
    previous_sha256 TEXT,
    paused INTEGER NOT NULL CHECK(paused IN (0,1)),
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL,
    revision TEXT NOT NULL,
    PRIMARY KEY(device_id, package_id)
);
CREATE INDEX IF NOT EXISTS spk_subscription_active ON spk_release_subscriptions(artifact_id);
CREATE INDEX IF NOT EXISTS spk_subscription_previous ON spk_release_subscriptions(previous_id);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_release_subscriptions','','按设备隔离的私有渠道与灰度供源'),
    ('spk_release_subscriptions','device_id','设备记录标识'),
    ('spk_release_subscriptions','package_id','订阅的套件标识'),
    ('spk_release_subscriptions','token_hash','随机订阅令牌的 SHA-256 摘要'),
    ('spk_release_subscriptions','bound_group','通过设备组授权时的组名，直接授权为空'),
    ('spk_release_subscriptions','model','签发时的完整 DSM 机型'),
    ('spk_release_subscriptions','architecture','签发时的处理器架构'),
    ('spk_release_subscriptions','channel','当前开发、测试或稳定渠道'),
    ('spk_release_subscriptions','artifact_id','当前供源的安装包标识'),
    ('spk_release_subscriptions','sha256','当前供源的原始制品摘要'),
    ('spk_release_subscriptions','previous_channel','可回退的上一个渠道'),
    ('spk_release_subscriptions','previous_id','可回退的上一份制品标识'),
    ('spk_release_subscriptions','previous_sha256','可回退的上一份制品原始摘要'),
    ('spk_release_subscriptions','paused','是否暂停供源'),
    ('spk_release_subscriptions','actor','最近一次更新的操作人'),
    ('spk_release_subscriptions','updated_at','最近更新时间，Unix 毫秒'),
    ('spk_release_subscriptions','revision','防止重复应用已过期预览的修订标识');

CREATE TABLE IF NOT EXISTS spk_acceptance_tasks (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    run_id TEXT NOT NULL,
    node_id TEXT NOT NULL,
    artifact_id TEXT NOT NULL,
    package_id TEXT NOT NULL,
    version TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_name TEXT NOT NULL,
    host TEXT NOT NULL,
    model TEXT,
    architecture TEXT,
    dsm_version TEXT,
    installed_version TEXT,
    state TEXT NOT NULL,
    message TEXT NOT NULL,
    actor TEXT,
    created_at INTEGER NOT NULL,
    authorized_at INTEGER,
    started_at INTEGER,
    completed_at INTEGER,
    deadline INTEGER NOT NULL,
    revision INTEGER NOT NULL,
    policy_json TEXT NOT NULL,
    checks_json TEXT NOT NULL,
    device_key TEXT NOT NULL,
    identity_hash TEXT NOT NULL,
    target_count INTEGER NOT NULL,
    cancel_requested INTEGER NOT NULL,
    UNIQUE(run_id,node_id,device_id),
    UNIQUE(run_id,node_id,device_key)
);
-- 验收告警入队凭据，避免事件归档后重复发送。
CREATE TABLE IF NOT EXISTS spk_acceptance_alerts (
    task_id TEXT PRIMARY KEY REFERENCES spk_acceptance_tasks(id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX IF NOT EXISTS spk_acceptance_locked ON spk_acceptance_tasks(device_key)
    WHERE state IN ('PREFLIGHT','INSTALLING','RECONCILING');
CREATE INDEX IF NOT EXISTS spk_acceptance_due ON spk_acceptance_tasks(state,deadline);
CREATE INDEX IF NOT EXISTS spk_acceptance_recent ON spk_acceptance_tasks(created_at);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_acceptance_alerts','','失败或需复核的验收任务通知记录'),
    ('spk_acceptance_alerts','task_id','已写入平台事件和通知队列的验收任务'),
    ('spk_acceptance_tasks','','流水线实机验收的按次授权、设备锁和证据'),
    ('spk_acceptance_tasks','id','验收任务及远端收据标识'),
    ('spk_acceptance_tasks','project_id','项目标识'),
    ('spk_acceptance_tasks','run_id','流程运行编号'),
    ('spk_acceptance_tasks','node_id','流程节点标识'),
    ('spk_acceptance_tasks','artifact_id','静态校验后的制品标识'),
    ('spk_acceptance_tasks','package_id','套件标识'),
    ('spk_acceptance_tasks','version','目标版本'),
    ('spk_acceptance_tasks','sha256','候选文件摘要'),
    ('spk_acceptance_tasks','device_id','授权设备标识'),
    ('spk_acceptance_tasks','device_name','设备名称快照'),
    ('spk_acceptance_tasks','host','待确认的设备地址'),
    ('spk_acceptance_tasks','model','设备机型'),
    ('spk_acceptance_tasks','architecture','设备架构'),
    ('spk_acceptance_tasks','dsm_version','固件版本'),
    ('spk_acceptance_tasks','installed_version','预检时原版本'),
    ('spk_acceptance_tasks','state','验收状态'),
    ('spk_acceptance_tasks','message','脱敏的进度或结论'),
    ('spk_acceptance_tasks','actor','本次授权管理员'),
    ('spk_acceptance_tasks','created_at','创建时间毫秒'),
    ('spk_acceptance_tasks','authorized_at','本次授权时间毫秒'),
    ('spk_acceptance_tasks','started_at','预检开始时间毫秒'),
    ('spk_acceptance_tasks','completed_at','结束时间毫秒'),
    ('spk_acceptance_tasks','deadline','当前等候授权或执行的截止时间毫秒'),
    ('spk_acceptance_tasks','revision','状态乐观锁'),
    ('spk_acceptance_tasks','policy_json','固定的本轮策略'),
    ('spk_acceptance_tasks','checks_json','脱敏的各项证据'),
    ('spk_acceptance_tasks','device_key','用于设备互斥的主机指纹'),
    ('spk_acceptance_tasks','identity_hash','设备配置摘要'),
    ('spk_acceptance_tasks','target_count','本轮冻结的目标数'),
    ('spk_acceptance_tasks','cancel_requested','运行中请求停止后保留锁直至执行线程退出');

CREATE INDEX IF NOT EXISTS spk_acceptance_by_artifact ON spk_acceptance_tasks(artifact_id,created_at);
CREATE TABLE IF NOT EXISTS spk_acceptance_requirements (
    artifact_id TEXT PRIMARY KEY REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    run_id TEXT NOT NULL
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_acceptance_requirements','','首次受实机验收约束的制品'),
    ('spk_acceptance_requirements','artifact_id','关联制品'),
    ('spk_acceptance_requirements','run_id','首次受约束的运行');

CREATE TABLE IF NOT EXISTS spk_matrix_requirements (
    artifact_id TEXT PRIMARY KEY REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    project_id TEXT NOT NULL,
    architecture TEXT NOT NULL,
    targets_json TEXT NOT NULL,
    approved_run TEXT,
    released_run TEXT
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_matrix_requirements','','多架构制品的首次整组晋级约束'),
    ('spk_matrix_requirements','artifact_id','制品标识'),
    ('spk_matrix_requirements','project_id','构建项目'),
    ('spk_matrix_requirements','architecture','本制品对应的矩阵目标'),
    ('spk_matrix_requirements','targets_json','不可削减的必需架构集合'),
    ('spk_matrix_requirements','approved_run','最近一次整组审批运行'),
    ('spk_matrix_requirements','released_run','首次整组发布运行');

CREATE TABLE IF NOT EXISTS spk_portable_templates (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL COLLATE NOCASE,
    description TEXT NOT NULL,
    version INTEGER NOT NULL CHECK(version > 0),
    source TEXT NOT NULL,
    digest TEXT NOT NULL,
    content TEXT NOT NULL,
    creator TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    UNIQUE(name, version)
);
CREATE TABLE IF NOT EXISTS spk_portable_drafts (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    template_id TEXT REFERENCES spk_portable_templates(id),
    revision TEXT,
    digest TEXT NOT NULL,
    workflow_json TEXT NOT NULL,
    context_digest TEXT NOT NULL,
    creator TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_spk_portable_drafts_project ON spk_portable_drafts(project_id, created_at);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_portable_templates','','可跨项目复用的不可变流程版本'),
    ('spk_portable_templates','id','模板版本标识'),
    ('spk_portable_templates','name','模板名称'),
    ('spk_portable_templates','description','适用范围说明'),
    ('spk_portable_templates','version','同名模板的版本序号'),
    ('spk_portable_templates','source','所需版本来源'),
    ('spk_portable_templates','digest','规范流程声明的 SHA-256'),
    ('spk_portable_templates','content','移除部署值的 JSON 声明'),
    ('spk_portable_templates','creator','发布账号'),
    ('spk_portable_templates','created_at','发布时间戳'),
    ('spk_portable_drafts','','待人工应用的独立导入草稿'),
    ('spk_portable_drafts','id','导入草稿标识'),
    ('spk_portable_drafts','project_id','目标项目'),
    ('spk_portable_drafts','template_id','所用模板版本，文件导入为空'),
    ('spk_portable_drafts','revision','预览时的目标工作流修订'),
    ('spk_portable_drafts','digest','来源文件规范声明的 SHA-256'),
    ('spk_portable_drafts','workflow_json','重新绑定后的未调度流程'),
    ('spk_portable_drafts','context_digest','目标项目配置摘要'),
    ('spk_portable_drafts','creator','导入账号'),
    ('spk_portable_drafts','created_at','草稿创建时间戳');

-- 工作流 Git 导入、导出的已核验来源，仅保存仓库和目标的引用。
CREATE TABLE IF NOT EXISTS spk_workflow_git_links (
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    source_project_id TEXT NOT NULL,
    repository TEXT NOT NULL,
    commit_sha TEXT NOT NULL CHECK(length(commit_sha)=40),
    file_path TEXT NOT NULL,
    digest TEXT NOT NULL CHECK(length(digest)=64),
    target_kind TEXT NOT NULL CHECK(target_kind IN ('DRAFT','REVISION')),
    target_id TEXT NOT NULL,
    actor TEXT NOT NULL,
    linked_at INTEGER NOT NULL,
    PRIMARY KEY(project_id,source_project_id,repository,commit_sha,file_path,digest,target_kind,target_id)
);
CREATE INDEX IF NOT EXISTS idx_workflow_git_links_recent ON spk_workflow_git_links(project_id,linked_at DESC);
INSERT OR REPLACE INTO spk_schema_comments (table_name,column_name,description) VALUES
    ('spk_workflow_git_links','','工作流导入草稿或已保存修订和指定 Git 提交之间的关联'),
    ('spk_workflow_git_links','project_id','目标项目标识'),
    ('spk_workflow_git_links','source_project_id','读取 Git 仓库配置的来源项目标识'),
    ('spk_workflow_git_links','repository','核实时的 HTTPS 仓库地址，不含凭证或查询参数'),
    ('spk_workflow_git_links','commit_sha','已核实的完整 Git 提交标识'),
    ('spk_workflow_git_links','file_path','仓库中的相对文件路径'),
    ('spk_workflow_git_links','digest','经过规范化的工作流文档摘要'),
    ('spk_workflow_git_links','target_kind','关联目标为迁移草稿或已保存的工作流修订'),
    ('spk_workflow_git_links','target_id','具体草稿或修订的标识'),
    ('spk_workflow_git_links','actor','首次登记来源的管理员'),
    ('spk_workflow_git_links','linked_at','首次关联时间，毫秒');

-- 首次授予项目角色后持续执行成员权限，撤销最后一个成员不会恢复历史指派入口。
CREATE TABLE IF NOT EXISTS spk_managed_projects (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS spk_project_members (
    project_id TEXT NOT NULL REFERENCES spk_managed_projects(project_id) ON DELETE CASCADE,
    username TEXT NOT NULL REFERENCES spk_admin_accounts(username) ON DELETE CASCADE,
    role TEXT NOT NULL CHECK(role IN ('DEVELOPER','REVIEWER','VIEWER')),
    PRIMARY KEY(project_id,username)
);
CREATE INDEX IF NOT EXISTS idx_spk_members_account ON spk_project_members(username,project_id);
CREATE TABLE IF NOT EXISTS spk_device_members (
    device_id TEXT NOT NULL REFERENCES spk_devices(id) ON DELETE CASCADE,
    username TEXT NOT NULL REFERENCES spk_admin_accounts(username) ON DELETE CASCADE,
    can_view INTEGER NOT NULL CHECK(can_view IN (0,1)),
    can_terminal INTEGER NOT NULL CHECK(can_terminal IN (0,1)),
    fingerprint TEXT,
    CHECK(can_view = 1 OR can_terminal = 1),
    CHECK(can_terminal = 0 OR fingerprint IS NOT NULL),
    PRIMARY KEY(device_id,username)
);
CREATE TABLE IF NOT EXISTS spk_member_drafts (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    revision TEXT,
    digest TEXT NOT NULL,
    format TEXT NOT NULL CHECK(format IN ('JSON','YAML')),
    content TEXT NOT NULL,
    creator TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('PENDING','APPROVED','REJECTED')),
    reviewer TEXT,
    reviewed_at INTEGER,
    note TEXT,
    CHECK(creator <> reviewer)
);
CREATE INDEX IF NOT EXISTS idx_spk_member_drafts_project ON spk_member_drafts(project_id,created_at DESC);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_managed_projects','','已启用成员授权的项目'),
    ('spk_managed_projects','project_id','纳管项目标识'),
    ('spk_project_members','','项目成员及唯一角色'),
    ('spk_project_members','project_id','授权项目标识'),
    ('spk_project_members','username','成员登录名'),
    ('spk_project_members','role','项目角色'),
    ('spk_device_members','','按设备独立授权的清单与交互终端'),
    ('spk_device_members','device_id','授权设备标识'),
    ('spk_device_members','username','成员登录名'),
    ('spk_device_members','can_view','允许查看脱敏设备清单'),
    ('spk_device_members','can_terminal','允许连接受信任的测试设备终端'),
    ('spk_device_members','fingerprint','授权时核对的测试设备主机指纹'),
    ('spk_member_drafts','','成员提交审批的独立工作流声明'),
    ('spk_member_drafts','id','草稿标识'),
    ('spk_member_drafts','project_id','所属项目'),
    ('spk_member_drafts','revision','提交时项目活动修订'),
    ('spk_member_drafts','digest','规范声明摘要'),
    ('spk_member_drafts','format','规范声明格式'),
    ('spk_member_drafts','content','待重新绑定的工作流声明'),
    ('spk_member_drafts','creator','提交人'),
    ('spk_member_drafts','created_at','提交时间戳'),
    ('spk_member_drafts','status','审核状态'),
    ('spk_member_drafts','reviewer','审核人'),
    ('spk_member_drafts','reviewed_at','审核时间戳'),
    ('spk_member_drafts','note','审核意见');

-- SSPKS 签发策略只能启用，轮换、私钥不可用及撤销不会取消签名要求。
CREATE TABLE IF NOT EXISTS spk_signing_policy (
    id INTEGER PRIMARY KEY CHECK(id=1),
    initialized_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS spk_signing_certificates (
    id TEXT PRIMARY KEY,
    fingerprint TEXT NOT NULL UNIQUE,
    der BLOB NOT NULL,
    subject TEXT NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('ACTIVE','RETIRED','REVOKED')),
    ciphertext BLOB,
    creator TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    retired_at INTEGER,
    revoked_at INTEGER,
    revoked_by TEXT,
    reason TEXT,
    CHECK((status='ACTIVE' AND ciphertext IS NOT NULL AND retired_at IS NULL)
        OR (status IN ('RETIRED','REVOKED') AND ciphertext IS NULL AND retired_at IS NOT NULL))
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_spk_signing_active ON spk_signing_certificates(status) WHERE status='ACTIVE';

-- 保留换签历史。始终只使用最后一条进行供源校验，不能退回旧签名。
CREATE TABLE IF NOT EXISTS spk_artifact_signatures (
    seq INTEGER PRIMARY KEY,
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    certificate_id TEXT NOT NULL REFERENCES spk_signing_certificates(id),
    fingerprint TEXT NOT NULL,
    signed_at INTEGER NOT NULL,
    signer TEXT NOT NULL,
    signature TEXT NOT NULL,
    UNIQUE(artifact_id,certificate_id)
);
CREATE INDEX IF NOT EXISTS idx_spk_signing_latest ON spk_artifact_signatures(artifact_id,seq DESC);
CREATE INDEX IF NOT EXISTS idx_spk_signing_cert ON spk_artifact_signatures(certificate_id);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_signing_policy','','SSPKS 独立签名强制策略'),
    ('spk_signing_policy','id','单例策略标识'),
    ('spk_signing_policy','initialized_at','首次启用时间戳'),
    ('spk_signing_certificates','','SSPKS 自签证书及签发凭据'),
    ('spk_signing_certificates','id','证书标识'),
    ('spk_signing_certificates','fingerprint','证书 DER 的 SHA-256 指纹'),
    ('spk_signing_certificates','der','公开证书二进制编码'),
    ('spk_signing_certificates','subject','证书主题'),
    ('spk_signing_certificates','status','生效、退役或撤销'),
    ('spk_signing_certificates','ciphertext','仅当前证书持有的加密私钥'),
    ('spk_signing_certificates','creator','签发管理员'),
    ('spk_signing_certificates','created_at','证书创建时间戳'),
    ('spk_signing_certificates','expires_at','有效期截止时间戳'),
    ('spk_signing_certificates','retired_at','私钥退役时间戳'),
    ('spk_signing_certificates','revoked_at','撤销时间戳'),
    ('spk_signing_certificates','revoked_by','撤销管理员'),
    ('spk_signing_certificates','reason','撤销原因'),
    ('spk_artifact_signatures','','制品独立签名与换签历史'),
    ('spk_artifact_signatures','seq','按签发顺序递增的序号'),
    ('spk_artifact_signatures','artifact_id','不可变制品标识'),
    ('spk_artifact_signatures','certificate_id','签发证书标识'),
    ('spk_artifact_signatures','fingerprint','签发时固定的证书指纹'),
    ('spk_artifact_signatures','signed_at','签发时间戳'),
    ('spk_artifact_signatures','signer','确认签发的管理员或入库服务'),
    ('spk_artifact_signatures','signature','清单 UTF-8 字节的 Ed25519 签名');

-- 按来源显式授权完整下载，默认关闭。与巡检计划同步更新。
CREATE TABLE IF NOT EXISTS spk_feed_download_plans (
    source_id TEXT PRIMARY KEY REFERENCES spk_feed_health(source_id) ON DELETE CASCADE,
    budget_mib INTEGER NOT NULL CHECK(budget_mib BETWEEN 0 AND 16384)
);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_feed_download_plans','','第三方公开源按次限额的完整下载计划'),
    ('spk_feed_download_plans','source_id','绑定的巡检计划标识'),
    ('spk_feed_download_plans','budget_mib','每次完整下载校验的 MiB 限额，零为轮换抽样');

-- 订阅级客户端证书绑定和灰度异常处理，原有订阅没有配置时保持手动。
CREATE TABLE IF NOT EXISTS spk_release_guards (
    device_id TEXT NOT NULL,
    package_id TEXT NOT NULL,
    certificate_sha256 TEXT,
    policy TEXT NOT NULL CHECK(policy IN ('OFF','PAUSE','ROLLBACK')),
    failure_threshold INTEGER NOT NULL CHECK(failure_threshold BETWEEN 1 AND 512),
    batch_id TEXT,
    started_at INTEGER NOT NULL,
    last_action TEXT,
    PRIMARY KEY(device_id,package_id),
    FOREIGN KEY(device_id,package_id) REFERENCES spk_release_subscriptions(device_id,package_id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS spk_guard_batch ON spk_release_guards(batch_id);
INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_release_guards','','按设备和套件配置的证书校验及灰度保护'),
    ('spk_release_guards','device_id','订阅设备标识'),
    ('spk_release_guards','package_id','订阅套件标识'),
    ('spk_release_guards','certificate_sha256','绑定的 TLS 客户端叶证书 SHA-256，空表示未启用'),
    ('spk_release_guards','policy','异常达到阈值时暂停、回退或不自动处理'),
    ('spk_release_guards','failure_threshold','同批次触发自动处理的异常设备数'),
    ('spk_release_guards','batch_id','当前受保护的分配批次，处理后清空'),
    ('spk_release_guards','started_at','当前保护批次开始的毫秒时间戳'),
    ('spk_release_guards','last_action','最近一次自动处理结果');

-- 独立脚本没有套件配方，试构建单独留存审阅记录。删除失败任务不能解除重放隔离。
CREATE TABLE IF NOT EXISTS spk_script_replays (
    task_id TEXT PRIMARY KEY,
    repair_id TEXT NOT NULL UNIQUE,
    requested_by TEXT NOT NULL,
    result_sha256 TEXT,
    approved_by TEXT
);

-- 通用验收配置按项目乐观更新。仅保存计划声明，不保存应用响应、样本或 AI 密钥。
CREATE TABLE IF NOT EXISTS spk_verification_policies (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    revision INTEGER NOT NULL CHECK (revision > 0),
    policy_json TEXT NOT NULL,
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);

-- 记录本次验收绑定的版本摘要，保留历史结论，不阻止正常清理旧 SPK。
CREATE TABLE IF NOT EXISTS spk_verification_reports (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    run_id TEXT,
    artifact_id TEXT,
    sha256 TEXT NOT NULL,
    revision INTEGER NOT NULL,
    actor TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('RUNNING','PASSED','FAILED','UNCOVERED')),
    message TEXT NOT NULL,
    ai_status TEXT NOT NULL,
    report_json TEXT,
    fingerprint TEXT,
    generated_checks TEXT
);
CREATE INDEX IF NOT EXISTS idx_verification_reports_recent
    ON spk_verification_reports(project_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_verification_reports_plans
    ON spk_verification_reports(project_id, revision, fingerprint, created_at DESC)
    WHERE generated_checks IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_verification_reports_release
    ON spk_verification_reports(project_id, revision, sha256 COLLATE NOCASE, created_at DESC);

INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_verification_policies','','项目自动验收策略'),
    ('spk_verification_policies','project_id','所属上游项目'),
    ('spk_verification_policies','revision','并发更新与证据复核使用的修订号'),
    ('spk_verification_policies','policy_json','经执行工具校验的声明式配置'),
    ('spk_verification_policies','actor','最后修改人'),
    ('spk_verification_policies','updated_at','修改时间（Unix 毫秒）'),
    ('spk_verification_reports','','隔离验收执行记录与结论'),
    ('spk_verification_reports','id','验收记录标识'),
    ('spk_verification_reports','project_id','所属上游项目'),
    ('spk_verification_reports','run_id','流水线运行标识，独立重跑时为空'),
    ('spk_verification_reports','artifact_id','制品标识，下载暂存包尚未入库时为空'),
    ('spk_verification_reports','sha256','已核验的安装包摘要'),
    ('spk_verification_reports','revision','执行所用的策略修订，默认值为零'),
    ('spk_verification_reports','actor','发起人或系统工作流'),
    ('spk_verification_reports','created_at','开始时间（Unix 毫秒）'),
    ('spk_verification_reports','status','执行状态或验收结果'),
    ('spk_verification_reports','message','界面提示'),
    ('spk_verification_reports','ai_status','模型辅助检查的应用状态'),
    ('spk_verification_reports','report_json','验收计划、依据、检查结果和诊断'),
    ('spk_verification_reports','fingerprint','制品分析证据指纹'),
    ('spk_verification_reports','generated_checks','经校验的模型补充检查，仅可复用成功记录');

-- 预留仅在绑定的有效租约期间计入负载，保留按尝试记录的实测峰值。
CREATE TABLE IF NOT EXISTS spk_build_reservations (
    attempt_id TEXT PRIMARY KEY REFERENCES spk_build_attempt_claims(attempt_id) ON DELETE CASCADE,
    host_id TEXT,
    memory_bytes INTEGER NOT NULL,
    cpu_millis INTEGER NOT NULL,
    disk_bytes INTEGER NOT NULL,
    sampled_at INTEGER,
    measured_memory INTEGER,
    peak_memory INTEGER,
    peak_cpu INTEGER
);
CREATE INDEX IF NOT EXISTS idx_build_claims_task_time ON spk_build_attempt_claims(task_id, claimed_at DESC);
CREATE TABLE IF NOT EXISTS spk_image_reservations (
    preparation_id TEXT PRIMARY KEY REFERENCES spk_build_image_preparations(id) ON DELETE CASCADE,
    attempt_id TEXT NOT NULL,
    host_id TEXT,
    memory_bytes INTEGER NOT NULL,
    cpu_millis INTEGER NOT NULL,
    disk_bytes INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_build_reservations', '', '按构建尝试记录资源预留和采样峰值'),
    ('spk_build_reservations', 'attempt_id', '构建领取标识'),
    ('spk_build_reservations', 'host_id', '宿主分组摘要，旧节点为空'),
    ('spk_build_reservations', 'memory_bytes', '预留内存字节'),
    ('spk_build_reservations', 'cpu_millis', '预留 CPU 毫核'),
    ('spk_build_reservations', 'disk_bytes', '预留工作空间字节'),
    ('spk_build_reservations', 'sampled_at', '收到最近有归属的采样时间'),
    ('spk_build_reservations', 'measured_memory', '采样时已使用的容器内存'),
    ('spk_build_reservations', 'peak_memory', '采样内存峰值字节'),
    ('spk_build_reservations', 'peak_cpu', '采样 CPU 峰值毫核'),
    ('spk_image_reservations', '', '镜像预热当前尝试的资源预留'),
    ('spk_image_reservations', 'preparation_id', '镜像预热任务'),
    ('spk_image_reservations', 'attempt_id', '当前领取标识'),
    ('spk_image_reservations', 'host_id', '宿主分组摘要，旧节点为空'),
    ('spk_image_reservations', 'memory_bytes', '预留内存字节'),
    ('spk_image_reservations', 'cpu_millis', '预留 CPU 毫核'),
    ('spk_image_reservations', 'disk_bytes', '预留缓存空间字节');

-- 仅主机管理身份在部署时配置。执行实例由调度器创建，排空后删除。
CREATE TABLE IF NOT EXISTS spk_worker_pools (
    pool TEXT PRIMARY KEY,
    host_id TEXT NOT NULL UNIQUE,
    last_seen INTEGER NOT NULL,
    revision INTEGER NOT NULL DEFAULT 0,
    mode TEXT NOT NULL DEFAULT 'AUTO',
    fixed INTEGER NOT NULL DEFAULT 1,
    minimum INTEGER NOT NULL DEFAULT 0,
    maximum INTEGER NOT NULL DEFAULT 2,
    scale_up_seconds INTEGER NOT NULL DEFAULT 15,
    idle_seconds INTEGER NOT NULL DEFAULT 600,
    cooldown_seconds INTEGER NOT NULL DEFAULT 180,
    demand_since INTEGER NOT NULL DEFAULT 0,
    changed_at INTEGER NOT NULL DEFAULT 0,
    reason TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS spk_worker_instances (
    name TEXT PRIMARY KEY,
    pool TEXT NOT NULL REFERENCES spk_worker_pools(pool),
    password_hash TEXT,
    pid INTEGER,
    retiring INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    last_busy INTEGER NOT NULL,
    intent TEXT
);
CREATE INDEX IF NOT EXISTS idx_worker_pool_instances ON spk_worker_instances(pool,created_at);
CREATE TABLE IF NOT EXISTS spk_worker_pool_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    pool TEXT NOT NULL REFERENCES spk_worker_pools(pool),
    at INTEGER NOT NULL,
    action TEXT NOT NULL,
    detail TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_worker_pool_events ON spk_worker_pool_events(pool,id);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_worker_pools', '', '已接入的平台调度主机与在线伸缩策略'),
    ('spk_worker_pools', 'pool', '主机管理身份名称'),
    ('spk_worker_pools', 'host_id', '唯一的宿主标识摘要'),
    ('spk_worker_pools', 'last_seen', '服务端最近接收管理进程心跳的毫秒时间'),
    ('spk_worker_pools', 'revision', '管理员策略修订号'),
    ('spk_worker_pools', 'mode', '固定数量、自动伸缩或维护排空'),
    ('spk_worker_pools', 'fixed', '固定模式的目标实例数'),
    ('spk_worker_pools', 'minimum', '自动模式的常驻实例数，允许为零'),
    ('spk_worker_pools', 'maximum', '自动模式的实例上限'),
    ('spk_worker_pools', 'scale_up_seconds', '增加实例前的持续需求秒数'),
    ('spk_worker_pools', 'idle_seconds', '多余实例连续空闲的回收时间秒数'),
    ('spk_worker_pools', 'cooldown_seconds', '缩容冷却秒数'),
    ('spk_worker_pools', 'demand_since', '连续发现可执行任务的起始毫秒时间'),
    ('spk_worker_pools', 'changed_at', '上次实例目标变更的毫秒时间'),
    ('spk_worker_pools', 'reason', '最近调度决策说明'),
    ('spk_worker_instances', '', '按需申请和存活中的执行实例，销毁后删除'),
    ('spk_worker_instances', 'name', '每次创建随机分配的独立执行身份'),
    ('spk_worker_instances', 'pool', '归属管理主机'),
    ('spk_worker_instances', 'password_hash', '执行实例临时认证凭证哈希'),
    ('spk_worker_instances', 'pid', '主机上报的操作系统执行进程编号'),
    ('spk_worker_instances', 'retiring', '已停止派单并等待进程退出的标志'),
    ('spk_worker_instances', 'created_at', '申请创建的毫秒时间'),
    ('spk_worker_instances', 'last_busy', '最近忙碌或创建的毫秒时间'),
    ('spk_worker_instances', 'intent', '防止多台主机重复启动的短期任务标识'),
    ('spk_worker_pool_events', '', '主机策略变更和实例生命周期审计记录'),
    ('spk_worker_pool_events', 'id', '事件序列号'),
    ('spk_worker_pool_events', 'pool', '归属主机'),
    ('spk_worker_pool_events', 'at', '事件发生的毫秒时间'),
    ('spk_worker_pool_events', 'action', '调度或管理动作'),
    ('spk_worker_pool_events', 'detail', '调度依据和执行结果');

-- 扩展表与原调度主表同生存期，已有实例池安装升级时保留身份、模式和原有修订。
CREATE TABLE IF NOT EXISTS spk_worker_pool_runtime (
    pool TEXT PRIMARY KEY REFERENCES spk_worker_pools(pool) ON DELETE CASCADE,
    scale_up_cooldown_seconds INTEGER NOT NULL DEFAULT 30,
    startup_timeout_seconds INTEGER NOT NULL DEFAULT 60,
    startup_retries INTEGER NOT NULL DEFAULT 3,
    cache_limit_mib INTEGER NOT NULL DEFAULT 4096,
    cache_retention_days INTEGER NOT NULL DEFAULT 7,
    starts INTEGER NOT NULL DEFAULT 0,
    startup_failures INTEGER NOT NULL DEFAULT 0,
    startup_millis INTEGER NOT NULL DEFAULT 0,
    recoveries INTEGER NOT NULL DEFAULT 0,
    destroyed INTEGER NOT NULL DEFAULT 0,
    queue_count INTEGER NOT NULL DEFAULT 0,
    queue_millis INTEGER NOT NULL DEFAULT 0,
    cleanup_pending INTEGER,
    containers_removed INTEGER,
    directories_removed INTEGER,
    cache_bytes_removed INTEGER,
    cache_hits INTEGER,
    cache_misses INTEGER,
    cleanup_errors INTEGER
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_worker_pool_runtime', '', '主机扩展策略、跨重启统计及最近一次清理报告'),
    ('spk_worker_pool_runtime', 'pool', '归属的主机管理名称'),
    ('spk_worker_pool_runtime', 'scale_up_cooldown_seconds', '扩容冷却秒数'),
    ('spk_worker_pool_runtime', 'startup_timeout_seconds', '创建后等待启动确认的最长秒数'),
    ('spk_worker_pool_runtime', 'startup_retries', '单个执行身份允许的追加启动次数'),
    ('spk_worker_pool_runtime', 'cache_limit_mib', '共享资源缓存上限，单位 MiB'),
    ('spk_worker_pool_runtime', 'cache_retention_days', '共享缓存保留天数'),
    ('spk_worker_pool_runtime', 'starts', '已确认启动的次数'),
    ('spk_worker_pool_runtime', 'startup_failures', '启动失败或超时次数'),
    ('spk_worker_pool_runtime', 'startup_millis', '已成功启动的累计耗时毫秒'),
    ('spk_worker_pool_runtime', 'recoveries', '已在失败后重新启动或由替代身份恢复的次数'),
    ('spk_worker_pool_runtime', 'destroyed', '已确认销毁的身份数'),
    ('spk_worker_pool_runtime', 'queue_count', '已领取构建次数，不含独立镜像预热'),
    ('spk_worker_pool_runtime', 'queue_millis', '已领取构建的累计排队时间毫秒'),
    ('spk_worker_pool_runtime', 'cleanup_pending', '当前待清理资源数'),
    ('spk_worker_pool_runtime', 'containers_removed', '本次管理进程累计清理容器数'),
    ('spk_worker_pool_runtime', 'directories_removed', '本次管理进程累计回收目录数'),
    ('spk_worker_pool_runtime', 'cache_bytes_removed', '本次管理进程累计回收缓存字节数'),
    ('spk_worker_pool_runtime', 'cache_hits', '本次管理进程累计缓存命中次数'),
    ('spk_worker_pool_runtime', 'cache_misses', '本次管理进程累计缓存未命中次数'),
    ('spk_worker_pool_runtime', 'cleanup_errors', '本次管理进程累计清理失败次数');
INSERT OR IGNORE INTO spk_worker_pool_runtime(pool) SELECT pool FROM spk_worker_pools;
CREATE TABLE IF NOT EXISTS spk_worker_instance_health (
    name TEXT PRIMARY KEY REFERENCES spk_worker_instances(name) ON DELETE CASCADE,
    failures INTEGER NOT NULL DEFAULT 0,
    retry_at INTEGER NOT NULL DEFAULT 0,
    started_at INTEGER NOT NULL DEFAULT 0,
    retiring_at INTEGER NOT NULL DEFAULT 0,
    warned INTEGER NOT NULL DEFAULT 0,
    replacement INTEGER NOT NULL DEFAULT 0
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_worker_instance_health', '', '当前执行身份的重试和排空状态'),
    ('spk_worker_instance_health', 'name', '动态执行身份'),
    ('spk_worker_instance_health', 'failures', '近期连续失败次数'),
    ('spk_worker_instance_health', 'retry_at', '下次允许启动的毫秒时间'),
    ('spk_worker_instance_health', 'started_at', '最近确认进程启动的毫秒时间'),
    ('spk_worker_instance_health', 'retiring_at', '开始排空的毫秒时间'),
    ('spk_worker_instance_health', 'warned', '是否已记录排空告警'),
    ('spk_worker_instance_health', 'replacement', '是否为失败后待启动的替代身份');
CREATE TABLE IF NOT EXISTS spk_worker_pool_trend (
    pool TEXT NOT NULL REFERENCES spk_worker_pools(pool) ON DELETE CASCADE,
    at INTEGER NOT NULL,
    cpu_percent INTEGER,
    available_bytes INTEGER,
    free_bytes INTEGER,
    docker_used_bytes INTEGER,
    running INTEGER NOT NULL,
    busy INTEGER NOT NULL,
    PRIMARY KEY(pool, at)
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_worker_pool_trend', '', '主机资源与进程负载最近六十个定期或变化样本'),
    ('spk_worker_pool_trend', 'pool', '归属主机管理名称'),
    ('spk_worker_pool_trend', 'at', '采样时刻，毫秒'),
    ('spk_worker_pool_trend', 'cpu_percent', '主机处理器使用百分比'),
    ('spk_worker_pool_trend', 'available_bytes', '主机可用内存字节'),
    ('spk_worker_pool_trend', 'free_bytes', '工作目录可用字节'),
    ('spk_worker_pool_trend', 'docker_used_bytes', '容器内存使用字节'),
    ('spk_worker_pool_trend', 'running', '在运行的执行进程数'),
    ('spk_worker_pool_trend', 'busy', '有在途任务的执行进程数');

CREATE TABLE IF NOT EXISTS spk_toolchain_cache (
    scope TEXT NOT NULL,
    requirements TEXT NOT NULL CHECK(json_valid(requirements)),
    image TEXT NOT NULL,
    toolchain_lock TEXT NOT NULL,
    tag TEXT NOT NULL,
    verified_at INTEGER NOT NULL,
    PRIMARY KEY(scope, requirements)
);
INSERT OR IGNORE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_toolchain_cache', '', '已验证的公共工具目录匹配结果，最多保留 128 条'),
    ('spk_toolchain_cache', 'scope', '经授权的来源与实际网络出口摘要'),
    ('spk_toolchain_cache', 'requirements', '模板、目标架构及去除证据路径的版本声明'),
    ('spk_toolchain_cache', 'image', '目标架构的不可变镜像摘要'),
    ('spk_toolchain_cache', 'toolchain_lock', '已校验的工具版本及补充工具摘要'),
    ('spk_toolchain_cache', 'tag', '发布标签，仅供展示'),
    ('spk_toolchain_cache', 'verified_at', '最近在线核验成功的 Unix 毫秒时间');

CREATE TABLE IF NOT EXISTS spk_toolchain_origin (
    id INTEGER PRIMARY KEY CHECK(id=1),
    selection TEXT NOT NULL,
    changed_by TEXT NOT NULL,
    changed_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_toolchain_origin','','工具目录管理员选源，独立于 Docker 拉取出口'),
 ('spk_toolchain_origin','id','固定为 1'),
 ('spk_toolchain_origin','changed_by','最近切换的管理员'),
 ('spk_toolchain_origin','changed_at','切换时间，Unix 毫秒');

INSERT OR REPLACE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_toolchain_origin','selection','部署授权 ID、@official 官方目录或 @managed: 加平台镜像站 ID');

CREATE TABLE IF NOT EXISTS spk_toolchain_mirrors (
    id TEXT PRIMARY KEY NOT NULL,
    host TEXT NOT NULL,
    cdn TEXT,
    revision INTEGER NOT NULL CHECK (revision > 0),
    changed_by TEXT NOT NULL,
    changed_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_toolchain_mirrors','','管理员登记的公开 OCI 版本目录，不授予 Worker 拉取权限'),
 ('spk_toolchain_mirrors','id','不可变的站点标识'),
 ('spk_toolchain_mirrors','host','HTTPS 镜像主机，固定 443 端口'),
 ('spk_toolchain_mirrors','cdn','可接收一次镜像文件跳转的精确域名'),
 ('spk_toolchain_mirrors','revision','每次保存重新生成的修订标识，用于并发校验'),
 ('spk_toolchain_mirrors','changed_by','最近保存的管理员'),
 ('spk_toolchain_mirrors','changed_at','保存时间，Unix 毫秒');

-- 模板每次编辑追加一行。审批只标记对应版本，绝不修改已保存的项目策略。
CREATE TABLE IF NOT EXISTS spk_verification_templates (
    id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    name TEXT NOT NULL,
    policy_json TEXT NOT NULL,
    actor TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    approved_by TEXT,
    approved_at INTEGER,
    PRIMARY KEY (id, revision),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL))
);
CREATE TABLE IF NOT EXISTS spk_verification_policy_history (
    project_id TEXT NOT NULL REFERENCES spk_verification_policies(project_id) ON DELETE CASCADE,
    revision INTEGER NOT NULL CHECK (revision > 0),
    policy_json TEXT NOT NULL,
    actor TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    template_id TEXT,
    template_revision INTEGER,
    PRIMARY KEY (project_id,revision),
    FOREIGN KEY (template_id,template_revision) REFERENCES spk_verification_templates(id,revision),
    CHECK ((template_id IS NULL) = (template_revision IS NULL))
);
-- 只为存量项目补当前快照，无法还原的早期修订不推断其内容。
INSERT OR IGNORE INTO spk_verification_policy_history(project_id,revision,policy_json,actor,created_at)
SELECT project_id,revision,policy_json,actor,updated_at FROM spk_verification_policies;
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_verification_templates','','跨项目复用的验收模板修订'),
 ('spk_verification_templates','id','模板唯一标识'),
 ('spk_verification_templates','revision','模板修订号'),
 ('spk_verification_templates','name','修订显示名称'),
 ('spk_verification_templates','policy_json','同版工具验证过的声明式策略'),
 ('spk_verification_templates','actor','创建本修订的管理员'),
 ('spk_verification_templates','created_at','创建时间，Unix 毫秒'),
 ('spk_verification_templates','approved_by','通过审批的管理员，草稿为空'),
 ('spk_verification_templates','approved_at','通过时间，Unix 毫秒'),
 ('spk_verification_policy_history','','项目验收配置修订与模板来源'),
 ('spk_verification_policy_history','project_id','所属项目'),
 ('spk_verification_policy_history','revision','项目策略修订，与报告关联'),
 ('spk_verification_policy_history','policy_json','包含项目覆盖项的生效配置'),
 ('spk_verification_policy_history','actor','保存策略的管理员'),
 ('spk_verification_policy_history','created_at','保存时间，Unix 毫秒'),
 ('spk_verification_policy_history','template_id','来源模板，独立策略为空'),
 ('spk_verification_policy_history','template_revision','固定的已审批模板修订');

-- 安装基线只导入可管理参数，执行器、密钥与强制检查仍由受信文件提供。
CREATE TABLE IF NOT EXISTS spk_trusted_binding_revisions (
    package_id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    source_hash TEXT NOT NULL,
    parameters TEXT NOT NULL,
    author TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    approved_by TEXT,
    approved_at INTEGER,
    restored_from INTEGER,
    PRIMARY KEY (package_id, revision),
    FOREIGN KEY (package_id, restored_from) REFERENCES spk_trusted_binding_revisions(package_id, revision),
    CHECK ((approved_at IS NULL) = (approved_by IS NULL))
);
CREATE TABLE IF NOT EXISTS spk_trusted_binding_reports (
    report_id TEXT PRIMARY KEY REFERENCES spk_verification_reports(id) ON DELETE CASCADE,
    package_id TEXT NOT NULL,
    revision INTEGER NOT NULL,
    FOREIGN KEY (package_id,revision) REFERENCES spk_trusted_binding_revisions(package_id,revision)
);
CREATE TABLE IF NOT EXISTS spk_trusted_binding_claims (
    task_id TEXT NOT NULL REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    package_id TEXT NOT NULL,
    revision INTEGER NOT NULL,
    PRIMARY KEY(task_id, package_id),
    FOREIGN KEY (package_id,revision) REFERENCES spk_trusted_binding_revisions(package_id,revision)
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_trusted_binding_revisions','','迁入受信验收规则的参数修订'),
 ('spk_trusted_binding_revisions','package_id','受信安装绑定的套件标识'),
 ('spk_trusted_binding_revisions','revision','从一开始递增的修订号'),
 ('spk_trusted_binding_revisions','source_hash','安装业务规则和迁移契约的摘要'),
 ('spk_trusted_binding_revisions','parameters','可配置字段的完整参数，不含执行脚本和凭据'),
 ('spk_trusted_binding_revisions','author','初始迁入来源或编辑管理员'),
 ('spk_trusted_binding_revisions','created_at','创建时间，Unix 毫秒'),
 ('spk_trusted_binding_revisions','approved_by','审核管理员，待审时为空'),
 ('spk_trusted_binding_revisions','approved_at','生效时间，Unix 毫秒'),
 ('spk_trusted_binding_revisions','restored_from','回滚所依据的历史修订'),
 ('spk_trusted_binding_reports','','受信业务检查回执对应的参数修订'),
 ('spk_trusted_binding_reports','report_id','验收报告编号'),
 ('spk_trusted_binding_reports','package_id','已核对的套件标识'),
 ('spk_trusted_binding_reports','revision','报告实际使用的审批修订'),
 ('spk_trusted_binding_claims','','构建任务领取时携带的受信验收参数版本'),
 ('spk_trusted_binding_claims','task_id','任务编号'),
 ('spk_trusted_binding_claims','package_id','绑定的套件标识'),
 ('spk_trusted_binding_claims','revision','本次租约使用的已审批修订号');

-- 删除 NAS 要保留绑定，避免自动发布静默切换为旧版未绑定规则。
CREATE TABLE IF NOT EXISTS spk_build_publication_targets (
    project_id TEXT PRIMARY KEY REFERENCES spk_build_automation(project_id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    model TEXT NOT NULL,
    architecture TEXT NOT NULL,
    firmware TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS spk_external_publication_targets (
    rule_id TEXT PRIMARY KEY REFERENCES spk_external_source_release_rules(rule_id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    model TEXT NOT NULL,
    architecture TEXT NOT NULL,
    firmware TEXT NOT NULL
);

INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_build_publication_targets','','构建自动发布的设备条件'),
 ('spk_build_publication_targets','project_id','项目自动化配置标识'),
 ('spk_build_publication_targets','device_id','验收设备标识，删除设备后保留'),
 ('spk_build_publication_targets','model','管理员确认的完整机型'),
 ('spk_build_publication_targets','architecture','管理员确认的设备架构'),
 ('spk_build_publication_targets','firmware','管理员确认的 DSM 版本与构建号'),
 ('spk_external_publication_targets','','第三方套件源自动发布的设备条件'),
 ('spk_external_publication_targets','rule_id','第三方套件源自动发布规则标识'),
 ('spk_external_publication_targets','device_id','验收设备标识，删除设备后保留'),
 ('spk_external_publication_targets','model','管理员确认的完整机型'),
 ('spk_external_publication_targets','architecture','管理员确认的设备架构'),
 ('spk_external_publication_targets','firmware','管理员确认的 DSM 版本与构建号');

CREATE TABLE IF NOT EXISTS upstream_forge_origins (
    origin TEXT PRIMARY KEY,
    provider TEXT NOT NULL CHECK(provider IN ('GIT','GITLAB','GITEE','FORGEJO')),
    revision INTEGER NOT NULL CHECK(revision > 0)
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('upstream_forge_origins','','已授权 HTTPS Git 来源的发行协议'),
 ('upstream_forge_origins','origin','部署授权的 HTTPS 来源，含非默认端口'),
 ('upstream_forge_origins','provider','发行版查询协议，GIT 仅使用稳定标签'),
 ('upstream_forge_origins','revision','协议变更修订号，防止并发覆盖');

-- 语言规则按修订整体替换，历史构建继续使用已审批的步骤和版本锁。
CREATE TABLE IF NOT EXISTS spk_language_rules (
    revision INTEGER PRIMARY KEY,
    rules_json TEXT NOT NULL,
    actor TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_language_rules','','平台构建语言识别和选型策略'),
 ('spk_language_rules','revision','递增修订号'),
 ('spk_language_rules','rules_json','声明式标记文件、版本约束和预设选择'),
 ('spk_language_rules','actor','修改管理员'),
 ('spk_language_rules','created_at','保存时间戳');

-- 自动构建采用的部署授权与分生态源顺序。凭据仅由 Worker 本地读取。
CREATE TABLE IF NOT EXISTS spk_dependency_sources (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    revision INTEGER NOT NULL,
    catalog TEXT NOT NULL,
    groups_json TEXT NOT NULL,
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_dependency_sources(id,revision,catalog,groups_json,actor,updated_at)
VALUES(1,0,'','[]','',0);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_dependency_sources','','自动构建分生态依赖源策略'),
 ('spk_dependency_sources','id','全局设置固定为 1'),
 ('spk_dependency_sources','revision','递增修订号'),
 ('spk_dependency_sources','catalog','已核对的部署授权摘要'),
 ('spk_dependency_sources','groups_json','按生态保存的来源与代理标识及其顺序'),
 ('spk_dependency_sources','actor','修改管理员'),
 ('spk_dependency_sources','updated_at','保存时间戳');

-- 检测预算独立保存，不更改 Worker 的路由修订和下载时限。
CREATE TABLE IF NOT EXISTS spk_dependency_timeouts (
    ecosystem TEXT PRIMARY KEY,
    revision INTEGER NOT NULL CHECK(revision > 0),
    connect_seconds INTEGER NOT NULL CHECK(connect_seconds BETWEEN 1 AND 30),
    file_seconds INTEGER NOT NULL CHECK(file_seconds BETWEEN 5 AND 300 AND file_seconds >= connect_seconds),
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_dependency_timeouts','','依赖源手动检测时限'),
 ('spk_dependency_timeouts','ecosystem','生态及用途标识'),
 ('spk_dependency_timeouts','revision','独立检测时限修订号'),
 ('spk_dependency_timeouts','connect_seconds','单次连接超时秒数'),
 ('spk_dependency_timeouts','file_seconds','单站样本验证总秒数'),
 ('spk_dependency_timeouts','actor','修改管理员'),
 ('spk_dependency_timeouts','updated_at','保存时间戳');

-- 每次尝试只接受一份下载摘要，日志清理时同步删除。
CREATE TABLE IF NOT EXISTS spk_dependency_activity (
    task_id TEXT NOT NULL,
    attempt_id TEXT NOT NULL,
    reported_at INTEGER NOT NULL,
    samples_json TEXT NOT NULL,
    PRIMARY KEY(task_id,attempt_id),
    FOREIGN KEY(task_id,attempt_id) REFERENCES spk_build_attempt_logs(task_id,attempt_id) ON DELETE CASCADE
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_dependency_activity','','最近 50 次有依赖下载统计的构建尝试'),
 ('spk_dependency_activity','task_id','所属构建任务标识'),
 ('spk_dependency_activity','attempt_id','所属构建尝试标识'),
 ('spk_dependency_activity','reported_at','平台接收统计的毫秒时间戳'),
 ('spk_dependency_activity','samples_json','按生态、来源和代理汇总的下载计数与耗时');

-- 主查询目标和独立编辑的多机型矩阵互不覆盖。
CREATE TABLE IF NOT EXISTS spk_external_source_targets (
    source_id TEXT PRIMARY KEY REFERENCES spk_external_sources(id) ON DELETE CASCADE,
    model TEXT NOT NULL
);

INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_external_source_targets','','第三方套件源的默认查询目标'),
 ('spk_external_source_targets','source_id','第三方套件源标识，其固件取自同一源配置'),
 ('spk_external_source_targets','model','默认查询的完整机型标识，决定查询时的 CPU 架构');

-- 可信导入只授权一次直传的确定内容，不修改来源表和工作流记录。
CREATE TABLE IF NOT EXISTS spk_trusted_imports (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT UNIQUE NOT NULL,
    artifact_id TEXT NOT NULL REFERENCES spk_artifacts(id) ON DELETE CASCADE,
    package_id TEXT NOT NULL,
    version TEXT NOT NULL,
    artifact_arch TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    source TEXT NOT NULL,
    model TEXT NOT NULL,
    arch TEXT NOT NULL,
    firmware TEXT NOT NULL,
    policy_version INTEGER NOT NULL,
    fingerprint TEXT NOT NULL,
    actor TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('RUNNING','FAILED','VERIFIED','APPROVED','REVOKED')),
    message TEXT NOT NULL,
    checks_json TEXT NOT NULL DEFAULT '[]',
    scope TEXT,
    reviewer TEXT,
    reviewed_at INTEGER,
    revoked_by TEXT,
    revoked_at INTEGER
);
CREATE INDEX IF NOT EXISTS spk_trusted_imports_by_artifact ON spk_trusted_imports(artifact_id,seq DESC);
CREATE INDEX IF NOT EXISTS spk_trusted_imports_active ON spk_trusted_imports(created_at) WHERE status='RUNNING';
INSERT OR REPLACE INTO spk_schema_comments (table_name, column_name, description) VALUES
    ('spk_trusted_imports','','逐制品可信导入的核验、人工授权与撤销凭据'),
    ('spk_trusted_imports','seq','申请顺序，仅最新一份可生效'),
    ('spk_trusted_imports','id','核验申请编号'),
    ('spk_trusted_imports','artifact_id','直传制品编号'),
    ('spk_trusted_imports','package_id','套件标识快照'),
    ('spk_trusted_imports','version','套件版本快照'),
    ('spk_trusted_imports','artifact_arch','制品声明架构'),
    ('spk_trusted_imports','sha256','独立核对的文件摘要'),
    ('spk_trusted_imports','source','管理员核对的无凭据来源地址'),
    ('spk_trusted_imports','model','验收目标机型'),
    ('spk_trusted_imports','arch','目标芯片'),
    ('spk_trusted_imports','firmware','目标系统版本'),
    ('spk_trusted_imports','policy_version','提交时的来源策略版本'),
    ('spk_trusted_imports','fingerprint','隔离验收规则摘要'),
    ('spk_trusted_imports','actor','发起管理员'),
    ('spk_trusted_imports','created_at','申请时间毫秒'),
    ('spk_trusted_imports','status','核验及授权状态'),
    ('spk_trusted_imports','message','核验结论'),
    ('spk_trusted_imports','checks_json','受信验收工具的检查明细'),
    ('spk_trusted_imports','scope','隔离验收范围'),
    ('spk_trusted_imports','reviewer','批准管理员'),
    ('spk_trusted_imports','reviewed_at','批准时间毫秒'),
    ('spk_trusted_imports','revoked_by','撤销管理员'),
    ('spk_trusted_imports','revoked_at','撤销时间毫秒');

-- 单次管理员确认只可由对应主机领取一次，过期或回执丢失均不自动重派。
CREATE TABLE IF NOT EXISTS spk_image_reclaims (
    id TEXT PRIMARY KEY,
    pool TEXT NOT NULL,
    host_id TEXT NOT NULL,
    image_id TEXT NOT NULL,
    last_used_at INTEGER NOT NULL,
    actor TEXT NOT NULL,
    requested_at INTEGER NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('QUEUED','DISPATCHED','SUCCEEDED','BLOCKED','FAILED','EXPIRED')),
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_spk_image_reclaims_id ON spk_image_reclaims(image_id, requested_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS idx_spk_image_reclaims_active ON spk_image_reclaims(image_id)
    WHERE state IN ('QUEUED','DISPATCHED');
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
    ('spk_image_reclaims','','受管试构建镜像单次回收授权与审计'),
    ('spk_image_reclaims','id','不可复用的操作标识'),
    ('spk_image_reclaims','pool','执行池'),
    ('spk_image_reclaims','host_id','绑定的主机摘要'),
    ('spk_image_reclaims','image_id','仅允许完整的无标签镜像标识'),
    ('spk_image_reclaims','last_used_at','管理员核对的最后使用时间'),
    ('spk_image_reclaims','actor','发起管理员'),
    ('spk_image_reclaims','requested_at','申请时间毫秒'),
    ('spk_image_reclaims','state','派发或执行结果'),
    ('spk_image_reclaims','updated_at','最后状态变化时间毫秒');

-- 管理员批准的项目执行环境候选。现有项目默认不开启替换。
CREATE TABLE IF NOT EXISTS spk_project_environment_policies (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    revision INTEGER NOT NULL CHECK (revision > 0),
    enabled INTEGER NOT NULL CHECK (enabled IN (0,1)),
    base_image TEXT NOT NULL,
    candidates_json TEXT NOT NULL CHECK(json_valid(candidates_json)),
    generate INTEGER NOT NULL CHECK(generate IN (0,1)),
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS spk_task_environment_plans (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    plan_json TEXT NOT NULL CHECK(json_valid(plan_json))
);
INSERT OR IGNORE INTO spk_schema_comments (table_name,column_name,description) VALUES
    ('spk_project_environment_policies','','项目级固定工具环境授权'),
    ('spk_project_environment_policies','project_id','授权项目标识'),
    ('spk_project_environment_policies','revision','授权修订号'),
    ('spk_project_environment_policies','enabled','是否为新任务启用'),
    ('spk_project_environment_policies','base_image','允许适配的本地镜像 ID'),
    ('spk_project_environment_policies','candidates_json','有序候选镜像 ID 数组'),
    ('spk_project_environment_policies','generate','允许组合本地独立镜像'),
    ('spk_project_environment_policies','actor','授权管理员'),
    ('spk_project_environment_policies','updated_at','授权时间毫秒'),
    ('spk_task_environment_plans','','任务使用的环境授权快照'),
    ('spk_task_environment_plans','task_id','关联任务'),
    ('spk_task_environment_plans','plan_json','入队时确认的固定环境授权');

CREATE TABLE IF NOT EXISTS platform_network_catalog (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    revision INTEGER NOT NULL CHECK (revision >= 0),
    digest TEXT NOT NULL,
    content TEXT NOT NULL,
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO platform_network_catalog(id,revision,digest,content,actor,updated_at)
VALUES(1,0,'','','',0);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('platform_network_catalog','','平台和执行端共用的网络授权清单'),
 ('platform_network_catalog','id','全局设置固定为 1'),
 ('platform_network_catalog','revision','递增修订，0 表示沿用部署配置'),
 ('platform_network_catalog','digest','对应 Worker 只读副本的 SHA-256 摘要'),
 ('platform_network_catalog','content','完整网络清单 JSON，不含凭据'),
 ('platform_network_catalog','actor','最近保存的管理员'),
 ('platform_network_catalog','updated_at','保存时间戳（毫秒）');

-- 工作台管理的依赖源与路由策略独立修订，保存时在同一事务中更新绑定摘要。
CREATE TABLE IF NOT EXISTS spk_dependency_catalog (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    revision INTEGER NOT NULL CHECK (revision >= 0),
    digest TEXT NOT NULL,
    content TEXT NOT NULL,
    actor TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_dependency_catalog(id,revision,digest,content,actor,updated_at)
VALUES(1,0,'','','',0);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
 ('spk_dependency_catalog','','管理员维护的依赖下载与工具元数据来源'),
 ('spk_dependency_catalog','id','全局设置固定为 1'),
 ('spk_dependency_catalog','revision','目录修订，0 表示沿用部署配置'),
 ('spk_dependency_catalog','digest','共享目录副本的 SHA-256 摘要'),
 ('spk_dependency_catalog','content','无凭据的依赖源授权清单'),
 ('spk_dependency_catalog','actor','最近修改管理员'),
 ('spk_dependency_catalog','updated_at','保存时间戳（毫秒）');

-- 异常引用须由管理员复核。后续轮询即使显示未变化也不能解除。
CREATE TABLE IF NOT EXISTS upstream_candidate_holds (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    token TEXT NOT NULL UNIQUE,
    reason TEXT NOT NULL,
    previous_ref TEXT NOT NULL,
    previous_sha TEXT NOT NULL,
    current_ref TEXT NOT NULL,
    current_sha TEXT NOT NULL,
    observed_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('upstream_candidate_holds','','异常版本自动执行与发布保护'),
('upstream_candidate_holds','project_id','上游项目'),
('upstream_candidate_holds','token','本次复核修订'),
('upstream_candidate_holds','reason','异常类型'),
('upstream_candidate_holds','previous_ref','上次引用'),
('upstream_candidate_holds','previous_sha','上次提交'),
('upstream_candidate_holds','current_ref','本次引用'),
('upstream_candidate_holds','current_sha','本次提交'),
('upstream_candidate_holds','observed_at','异常首次出现或候选变更的毫秒时间');

-- 一次只接受该项目的一份接入任务，最终状态不保留配方或服务脚本。
CREATE TABLE IF NOT EXISTS upstream_workflow_onboarding (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    id TEXT NOT NULL UNIQUE,
    actor TEXT NOT NULL,
    submitted_at INTEGER NOT NULL,
    request_json TEXT,
    state TEXT NOT NULL CHECK(state IN ('PENDING','APPLYING','ENABLED','FAILED')),
    message TEXT,
    CHECK ((request_json IS NULL) = (state IN ('ENABLED','FAILED')))
);
CREATE INDEX IF NOT EXISTS idx_workflow_onboarding_pending
    ON upstream_workflow_onboarding (state, submitted_at);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('upstream_workflow_onboarding','','当前项目最近一次自动接入回执及尚未启用的确认请求'),
('upstream_workflow_onboarding','project_id','项目标识，删除项目时一并清除'),
('upstream_workflow_onboarding','id','后台接入请求标识'),
('upstream_workflow_onboarding','actor','已确认接入的管理员'),
('upstream_workflow_onboarding','submitted_at','接收请求的毫秒时间'),
('upstream_workflow_onboarding','request_json','项目快照和接入草稿，成功或失败后清除'),
('upstream_workflow_onboarding','state','待启用、事务内处理、已启用或失败'),
('upstream_workflow_onboarding','message','失败原因，不含脚本和明文凭据');

CREATE TABLE IF NOT EXISTS upstream_schedule_inputs (
    check_id TEXT PRIMARY KEY REFERENCES upstream_workflow_schedule_checks(id) ON DELETE CASCADE,
    revision TEXT NOT NULL,
    attempt INTEGER NOT NULL CHECK(attempt >= 0)
);
CREATE INDEX IF NOT EXISTS upstream_checks_active ON upstream_workflow_schedule_checks(checked_at) WHERE outcome='CHECKING';
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('upstream_schedule_inputs','','调度中断后的输入复核和补查预算'),
('upstream_schedule_inputs','check_id','同事务领取的版本检查'),
('upstream_schedule_inputs','revision','项目、流水线和调度配置指纹'),
('upstream_schedule_inputs','attempt','本轮已用补查次数');

-- 复用只转移已审批的差异，试构建证据和审批必须重新取得。
CREATE TABLE IF NOT EXISTS spk_ai_repair_reuse (
    repair_id TEXT PRIMARY KEY REFERENCES spk_ai_recipe_repairs(id) ON DELETE CASCADE,
    task_id TEXT NOT NULL REFERENCES spk_build_tasks(id) ON DELETE CASCADE,
    source_repair_id TEXT NOT NULL,
    UNIQUE(task_id,source_repair_id)
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('spk_ai_repair_reuse','','失败任务采用的已核验历史修复来源'),
('spk_ai_repair_reuse','repair_id','本次独立试构建对应的修复标识'),
('spk_ai_repair_reuse','task_id','本次失败任务标识'),
('spk_ai_repair_reuse','source_repair_id','原始已审批建议，仅供追溯');

-- 发布配方默认仍只带入构建字段。完整接入需单独授权，固定项目仓库及配方版本。
CREATE TABLE IF NOT EXISTS upstream_recipe_grants (
    id TEXT PRIMARY KEY,
    recipe_key TEXT NOT NULL,
    version INTEGER NOT NULL,
    source_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    source_repository TEXT NOT NULL,
    target_id TEXT REFERENCES upstream_projects(id) ON DELETE CASCADE,
    target_repository TEXT NOT NULL,
    actor TEXT NOT NULL,
    granted_at INTEGER NOT NULL,
    FOREIGN KEY(recipe_key,version) REFERENCES spk_build_recipe_versions(recipe_key,version) ON DELETE CASCADE,
    CHECK (target_id IS NULL OR source_id <> target_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_recipe_grants_version_scope
    ON upstream_recipe_grants(recipe_key,version,source_id,COALESCE(target_id,''),target_repository);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('upstream_recipe_grants','','指定项目或同一 Git 组织的整套配方接入授权'),
('upstream_recipe_grants','id','撤销后失效的授权标识'),
('upstream_recipe_grants','recipe_key','已发布配方标识'),
('upstream_recipe_grants','version','已发布的不可变版本'),
('upstream_recipe_grants','source_id','授权来源项目'),
('upstream_recipe_grants','source_repository','授权时来源项目的仓库地址'),
('upstream_recipe_grants','target_id','目标项目标识，空值表示指定 Git 组织'),
('upstream_recipe_grants','target_repository','固定仓库或精确的 HTTPS 组织路径'),
('upstream_recipe_grants','actor','授权管理员'),
('upstream_recipe_grants','granted_at','授权的毫秒时间');

-- 与制品状态在同一事务写入。节点回执未返回时只能核实原批次，不能重新发布。
CREATE TABLE IF NOT EXISTS upstream_publication_receipts (
    run_id TEXT NOT NULL REFERENCES upstream_workflow_runs(id) ON DELETE CASCADE,
    node_id TEXT NOT NULL,
    artifact_id TEXT NOT NULL,
    sha256 TEXT NOT NULL CHECK(length(sha256)=64),
    PRIMARY KEY(run_id,node_id,artifact_id)
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('upstream_publication_receipts','','流水线发布节点已提交的完整制品集合'),
('upstream_publication_receipts','run_id','不可变运行快照标识'),
('upstream_publication_receipts','node_id','原始发布节点标识'),
('upstream_publication_receipts','artifact_id','已核对制品标识'),
('upstream_publication_receipts','sha256','发布时校验的文件内容摘要');

-- 原凭据记录更新时，使旧任务的修复授权永久失效。仅记录任务，不复制原用户、凭证或密文。
CREATE TABLE IF NOT EXISTS spk_replay_git_revocations (
    task_id TEXT PRIMARY KEY REFERENCES spk_build_tasks(id) ON DELETE CASCADE
);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('spk_replay_git_revocations','','更换或停用 Git 凭据时失效的修复授权'),
('spk_replay_git_revocations','task_id','不可继续复用授权的原任务或试构建标识');

CREATE TABLE IF NOT EXISTS upstream_workflow_discovery (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    id TEXT NOT NULL UNIQUE,
    actor TEXT NOT NULL,
    submitted_at INTEGER NOT NULL,
    project_json TEXT,
    mode TEXT NOT NULL CHECK(mode IN ('auto','source','release')),
    state TEXT NOT NULL CHECK(state IN ('PENDING','READY','FAILED')),
    lease_until INTEGER NOT NULL DEFAULT 0,
    commit_sha TEXT,
    message TEXT,
    CHECK ((project_json IS NOT NULL) = (state='PENDING'))
);
CREATE INDEX IF NOT EXISTS idx_workflow_discovery_pending
    ON upstream_workflow_discovery (state, lease_until, submitted_at);
INSERT OR IGNORE INTO spk_schema_comments(table_name,column_name,description) VALUES
('upstream_workflow_discovery','','自动接入的版本发现与固定提交声明分析回执'),
('upstream_workflow_discovery','project_id','项目标识，删除项目时一并清除'),
('upstream_workflow_discovery','id','识别请求标识'),
('upstream_workflow_discovery','actor','提交识别请求的管理员'),
('upstream_workflow_discovery','submitted_at','接收请求的毫秒时间'),
('upstream_workflow_discovery','project_json','项目配置快照，识别结束后清空'),
('upstream_workflow_discovery','mode','自动、仅源码或仅发行附件'),
('upstream_workflow_discovery','state','待识别、识别完成或识别失败'),
('upstream_workflow_discovery','lease_until','执行者租约到期毫秒时间'),
('upstream_workflow_discovery','commit_sha','识别成功的固定提交'),
('upstream_workflow_discovery','message','识别失败摘要');

CREATE TABLE IF NOT EXISTS upstream_release_status (
    project_id TEXT PRIMARY KEY REFERENCES upstream_projects(id) ON DELETE CASCADE,
    current_ref TEXT,
    highest_ref TEXT,
    identity_key TEXT,
    highest_key TEXT,
    generation TEXT NOT NULL,
    is_reissue INTEGER NOT NULL CHECK (is_reissue IN (0,1)),
    status TEXT NOT NULL,
    reason TEXT NOT NULL,
    checked_at INTEGER
);
INSERT OR REPLACE INTO spk_schema_comments (table_name,column_name,description) VALUES
('upstream_release_status','','项目上游最高版本及当前观测'),
('upstream_release_status','project_id','项目标识'),
('upstream_release_status','current_ref','当前上游标签'),
('upstream_release_status','highest_ref','跟踪期间最高标签'),
('upstream_release_status','identity_key','当前提交与附件的组合摘要'),
('upstream_release_status','highest_key','最高标签最近一次有效内容的摘要'),
('upstream_release_status','generation','内容变化批次'),
('upstream_release_status','is_reissue','本批次是否同名重发'),
('upstream_release_status','status','跟踪状态'),
('upstream_release_status','reason','状态说明'),
('upstream_release_status','checked_at','最近一次有效检查时间，毫秒');
CREATE TABLE IF NOT EXISTS upstream_release_runs (
    run_id TEXT PRIMARY KEY REFERENCES upstream_workflow_runs(id) ON DELETE CASCADE,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    is_reissue INTEGER NOT NULL CHECK (is_reissue IN (0,1)),
    identity_key TEXT NOT NULL,
    generation TEXT NOT NULL
);
INSERT OR REPLACE INTO spk_schema_comments (table_name,column_name,description) VALUES
('upstream_release_runs','','发行内容与流水线运行的固定关联'),
('upstream_release_runs','run_id','根运行标识'),
('upstream_release_runs','project_id','项目标识'),
('upstream_release_runs','is_reissue','同名重发标记'),
('upstream_release_runs','identity_key','本次运行绑定的提交与附件摘要'),
('upstream_release_runs','generation','入队时的内容批次');
CREATE INDEX IF NOT EXISTS idx_upstream_release_generation ON upstream_release_runs(project_id,generation);

-- 重发批次独立预约。删除运行历史仍保留修订序号，删除项目时与原有预留表一起回收。
CREATE TABLE IF NOT EXISTS spk_reissue_versions (
    package_id TEXT NOT NULL,
    base TEXT NOT NULL,
    revision INTEGER NOT NULL,
    project_id TEXT NOT NULL REFERENCES upstream_projects(id) ON DELETE CASCADE,
    workflow_revision TEXT NOT NULL,
    commit_sha TEXT NOT NULL,
    tag_revision INTEGER NOT NULL CHECK (tag_revision BETWEEN 0 AND 999999999),
    release_run_id TEXT NOT NULL,
    PRIMARY KEY (package_id, base, revision),
    UNIQUE (project_id, workflow_revision, commit_sha, package_id, base, tag_revision, release_run_id)
);
INSERT OR IGNORE INTO spk_schema_comments (table_name,column_name,description) VALUES
('spk_reissue_versions','','同名标签或发行附件改变后的 SPK 修订预约'),
('spk_reissue_versions','package_id','套件标识'),
('spk_reissue_versions','base','套件基础版本'),
('spk_reissue_versions','revision','实际分配的套件修订号'),
('spk_reissue_versions','project_id','所属上游项目'),
('spk_reissue_versions','workflow_revision','冻结的流水线修订'),
('spk_reissue_versions','commit_sha','本次固定的源码提交'),
('spk_reissue_versions','tag_revision','上游标签中的数字修订号，普通标签取零'),
('spk_reissue_versions','release_run_id','本次重发的根运行标识');
