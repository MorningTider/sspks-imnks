-- 防止在合并旧配置时静默丢弃缺少主记录的行。
CREATE TEMP TABLE migration_v2_integrity (valid INTEGER NOT NULL CHECK (valid = 1));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_task_pipelines old WHERE NOT EXISTS (SELECT 1 FROM spk_build_tasks parent WHERE parent.id = old.task_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_task_package_versions old WHERE NOT EXISTS (SELECT 1 FROM spk_build_tasks parent WHERE parent.id = old.task_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_recipe_digests old WHERE NOT EXISTS (SELECT 1 FROM spk_build_tasks parent WHERE parent.id = old.task_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_pipeline_schema_versions old WHERE NOT EXISTS (SELECT 1 FROM spk_build_pipeline_revisions parent WHERE parent.id = old.revision_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_pipeline_upgrade_hooks old WHERE NOT EXISTS (SELECT 1 FROM spk_build_pipeline_revisions parent WHERE parent.id = old.revision_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM upstream_deployment_policies old WHERE NOT EXISTS (SELECT 1 FROM upstream_projects parent WHERE parent.id = old.project_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM upstream_release_policies old WHERE NOT EXISTS (SELECT 1 FROM upstream_projects parent WHERE parent.id = old.project_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM upstream_release_asset_rules old WHERE NOT EXISTS (SELECT 1 FROM upstream_projects parent WHERE parent.id = old.project_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_automatic_tasks old WHERE NOT EXISTS (SELECT 1 FROM spk_build_tasks parent WHERE parent.id = old.task_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_task_git_sources old WHERE NOT EXISTS (SELECT 1 FROM spk_build_tasks parent WHERE parent.id = old.task_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_manual_uploads old WHERE NOT EXISTS (SELECT 1 FROM spk_artifacts parent WHERE parent.id = old.artifact_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_automation_queue old WHERE NOT EXISTS (SELECT 1 FROM spk_build_automation parent WHERE parent.project_id = old.project_id));
INSERT INTO migration_v2_integrity SELECT NOT EXISTS (SELECT 1 FROM spk_build_automation_release old WHERE NOT EXISTS (SELECT 1 FROM spk_build_automation parent WHERE parent.project_id = old.project_id));
DROP TABLE migration_v2_integrity;

-- 固定的流水线修订、SPK 版本、配方摘要、自动排队标识和 Git 访问要求随任务保存。
ALTER TABLE spk_build_tasks ADD COLUMN pipeline_revision_id TEXT REFERENCES spk_build_pipeline_revisions(id);
ALTER TABLE spk_build_tasks ADD COLUMN package_version TEXT;
ALTER TABLE spk_build_tasks ADD COLUMN recipe_sha256 TEXT;
ALTER TABLE spk_build_tasks ADD COLUMN automatic_task INTEGER NOT NULL DEFAULT 0 CHECK (automatic_task IN (0, 1));
ALTER TABLE spk_build_tasks ADD COLUMN https_git_required INTEGER NOT NULL DEFAULT 0 CHECK (https_git_required IN (0, 1));
ALTER TABLE spk_build_tasks ADD COLUMN git_credential_id TEXT REFERENCES upstream_git_credentials(id);
UPDATE spk_build_tasks SET
    pipeline_revision_id = (SELECT pipeline_revision_id FROM spk_build_task_pipelines WHERE task_id = spk_build_tasks.id),
    package_version = (SELECT package_version FROM spk_build_task_package_versions WHERE task_id = spk_build_tasks.id),
    recipe_sha256 = (SELECT recipe_sha256 FROM spk_build_recipe_digests WHERE task_id = spk_build_tasks.id),
    automatic_task = EXISTS (SELECT 1 FROM spk_build_automatic_tasks WHERE task_id = spk_build_tasks.id),
    https_git_required = EXISTS (SELECT 1 FROM spk_build_task_git_sources WHERE task_id = spk_build_tasks.id),
    git_credential_id = (SELECT credential_id FROM spk_build_task_git_sources WHERE task_id = spk_build_tasks.id);
DROP TABLE spk_build_task_pipelines;
DROP TABLE spk_build_task_package_versions;
DROP TABLE spk_build_recipe_digests;
DROP TABLE spk_build_automatic_tasks;
DROP TABLE spk_build_task_git_sources;

-- 流水线配置格式与升级脚本随修订保存，旧修订沿用格式版本 1。
ALTER TABLE spk_build_pipeline_revisions ADD COLUMN schema_version INTEGER NOT NULL DEFAULT 1 CHECK (schema_version > 0);
ALTER TABLE spk_build_pipeline_revisions ADD COLUMN pre_upgrade TEXT;
ALTER TABLE spk_build_pipeline_revisions ADD COLUMN post_upgrade TEXT;
UPDATE spk_build_pipeline_revisions SET
    schema_version = COALESCE((SELECT schema_version FROM spk_build_pipeline_schema_versions WHERE revision_id = spk_build_pipeline_revisions.id), 1),
    pre_upgrade = (SELECT pre_upgrade FROM spk_build_pipeline_upgrade_hooks WHERE revision_id = spk_build_pipeline_revisions.id),
    post_upgrade = (SELECT post_upgrade FROM spk_build_pipeline_upgrade_hooks WHERE revision_id = spk_build_pipeline_revisions.id);
DROP TABLE spk_build_pipeline_schema_versions;
DROP TABLE spk_build_pipeline_upgrade_hooks;

-- 上游项目的部署策略、预发布开关和 Release 附件筛选随项目保存。
ALTER TABLE upstream_projects ADD COLUMN deployment_policy TEXT NOT NULL DEFAULT 'NATIVE_PREFERRED' CHECK (deployment_policy IN ('NATIVE_PREFERRED', 'NATIVE_ONLY', 'CONTAINER_ALLOWED'));
ALTER TABLE upstream_projects ADD COLUMN include_prereleases INTEGER NOT NULL DEFAULT 0 CHECK (include_prereleases IN (0, 1));
ALTER TABLE upstream_projects ADD COLUMN release_asset_suffix TEXT;
UPDATE upstream_projects SET
    deployment_policy = COALESCE((SELECT policy FROM upstream_deployment_policies WHERE project_id = upstream_projects.id), 'NATIVE_PREFERRED'),
    include_prereleases = COALESCE((SELECT include_prereleases FROM upstream_release_policies WHERE project_id = upstream_projects.id), 0),
    release_asset_suffix = (SELECT asset_suffix FROM upstream_release_asset_rules WHERE project_id = upstream_projects.id);
DROP TABLE upstream_deployment_policies;
DROP TABLE upstream_release_policies;
DROP TABLE upstream_release_asset_rules;

-- 安装包的手动上传来源标识与安装包使用同一主键。
ALTER TABLE spk_artifacts ADD COLUMN manual_upload INTEGER NOT NULL DEFAULT 0 CHECK (manual_upload IN (0, 1));
UPDATE spk_artifacts SET manual_upload = EXISTS (
    SELECT 1 FROM spk_manual_uploads WHERE artifact_id = spk_artifacts.id
);
DROP TABLE spk_manual_uploads;

-- 同一自动构建策略统一保存排队规则及实机验证目标。
ALTER TABLE spk_build_automation ADD COLUMN keep_latest INTEGER CHECK (keep_latest IN (0, 1));
ALTER TABLE spk_build_automation ADD COLUMN publish_firmware TEXT;
UPDATE spk_build_automation SET
    keep_latest = (SELECT keep_latest FROM spk_build_automation_queue WHERE project_id = spk_build_automation.project_id),
    publish_firmware = (SELECT firmware FROM spk_build_automation_release WHERE project_id = spk_build_automation.project_id);
DROP TABLE spk_build_automation_queue;
DROP TABLE spk_build_automation_release;

-- 套件发布状态变更及操作审计。
CREATE TABLE spk_publication_events_v2 (
    id VARCHAR(36) PRIMARY KEY,
    artifact_id VARCHAR(36) NOT NULL REFERENCES spk_artifacts(id),
    previous_state VARCHAR(32) NOT NULL,
    new_state VARCHAR(32) NOT NULL,
    actor VARCHAR(255) NOT NULL,
    occurred_at VARCHAR(40) NOT NULL
);
INSERT INTO spk_publication_events_v2 SELECT * FROM spk_publication_events ORDER BY rowid;
DROP TABLE spk_publication_events;
ALTER TABLE spk_publication_events_v2 RENAME TO spk_publication_events;

-- 自定义流水线修订的有序构建阶段与产物路径。
CREATE TABLE spk_build_pipeline_stages_v2 (
    revision_id TEXT NOT NULL REFERENCES spk_build_pipeline_revisions(id),
    position INTEGER NOT NULL,
    name TEXT NOT NULL,
    image TEXT NOT NULL,
    work_directory TEXT NOT NULL,
    command TEXT NOT NULL,
    artifact_path TEXT NOT NULL,
    PRIMARY KEY (revision_id, position)
);
INSERT INTO spk_build_pipeline_stages_v2 SELECT * FROM spk_build_pipeline_stages ORDER BY rowid;
DROP TABLE spk_build_pipeline_stages;
ALTER TABLE spk_build_pipeline_stages_v2 RENAME TO spk_build_pipeline_stages;

-- Worker 领取任务、历史追溯、发布审计和安装包列表的查询索引。
CREATE INDEX idx_build_tasks_queue ON spk_build_tasks(state, queued_at, id);
CREATE INDEX idx_build_tasks_lease ON spk_build_tasks(state, lease_until);
CREATE INDEX idx_build_tasks_artifact ON spk_build_tasks(artifact_id);
CREATE INDEX idx_publication_artifact ON spk_publication_events(artifact_id, new_state, occurred_at);
CREATE INDEX idx_upstream_import_artifact ON upstream_imports(artifact_id);
CREATE INDEX idx_external_import_artifact ON spk_external_imports(artifact_id);
CREATE INDEX idx_artifacts_created ON spk_artifacts(created_at DESC, id DESC);
CREATE INDEX idx_artifacts_state_created ON spk_artifacts(state, created_at DESC, id DESC);
