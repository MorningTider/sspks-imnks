package com.morningtider.spk.artifact.entity;

/** 自动发布规则固定的实机验收条件。 */
public record PublicationTargetDo(String deviceId,
    String model,
    String architecture,
    String firmware) {}
