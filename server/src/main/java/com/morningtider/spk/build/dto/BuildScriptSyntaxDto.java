package com.morningtider.spk.build.dto;

/**
 * 编辑器可定位的静态代码检查结果。
 */
public record BuildScriptSyntaxDto(boolean valid,
    Integer line,
    Integer column,
    String message) {}
