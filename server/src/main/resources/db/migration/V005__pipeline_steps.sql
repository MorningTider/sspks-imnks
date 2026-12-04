-- 流水线修订选择用于 SPK 组包的步骤，旧修订沿用原主构建模板。
ALTER TABLE spk_build_pipeline_revisions ADD COLUMN package_step TEXT;

-- 流水线构建步骤按修订保存执行器、引用的前序产物与归档路径。
CREATE TABLE spk_build_pipeline_steps_v5 (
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
INSERT INTO spk_build_pipeline_steps_v5 (
    revision_id, position, name, image, work_directory, command, artifact_path, executor
)
SELECT revision_id, position, name, image, work_directory, command, artifact_path, executor
FROM spk_build_pipeline_stages;
DROP TABLE spk_build_pipeline_stages;
ALTER TABLE spk_build_pipeline_steps_v5 RENAME TO spk_build_pipeline_stages;
