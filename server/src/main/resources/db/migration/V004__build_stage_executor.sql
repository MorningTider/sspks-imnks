-- 流水线前置阶段的脚本执行器，历史 Bash 阶段沿用 shell。
ALTER TABLE spk_build_pipeline_stages
ADD COLUMN executor TEXT NOT NULL DEFAULT 'shell' CHECK (executor IN ('shell', 'python'));
