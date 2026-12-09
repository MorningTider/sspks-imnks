package com.morningtider.spk.artifact.dto;

/** 失败上传的可查询记录，只保留文件名和平台诊断。 */
public record SpkUploadFailure(String id,
    String fileName,
    long sizeBytes,
    String errorCode,
    String reason,
    String actor,
    long occurredAt) {}
