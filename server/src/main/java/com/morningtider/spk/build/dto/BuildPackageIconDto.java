package com.morningtider.spk.build.dto;

/** 打包节点对套件中心图标的选择。 */
public record BuildPackageIconDto(Mode mode, String upload, String revisionId) {
    public enum Mode {
        PROJECT,
        ARCHIVE,
        UPLOAD,
        KEEP,
    }
}
