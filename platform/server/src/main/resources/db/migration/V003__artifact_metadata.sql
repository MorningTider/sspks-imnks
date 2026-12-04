-- 将作者、说明和兼容声明随安装包保存，旧安装包启动时按原文件补录。
ALTER TABLE spk_artifacts ADD COLUMN maintainer TEXT;
ALTER TABLE spk_artifacts ADD COLUMN description TEXT;
ALTER TABLE spk_artifacts ADD COLUMN minimum_dsm TEXT;
ALTER TABLE spk_artifacts ADD COLUMN maximum_dsm TEXT;
ALTER TABLE spk_artifacts ADD COLUMN models TEXT;
ALTER TABLE spk_artifacts ADD COLUMN excluded_models TEXT;
ALTER TABLE spk_artifacts ADD COLUMN excluded_architectures TEXT;
ALTER TABLE spk_artifacts ADD COLUMN metadata_recorded INTEGER NOT NULL DEFAULT 0 CHECK (metadata_recorded IN (0, 1));
