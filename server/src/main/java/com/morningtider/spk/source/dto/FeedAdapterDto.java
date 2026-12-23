package com.morningtider.spk.source.dto;

import java.util.Map;

/**
 * 声明式公开目录适配规则。只接受公开请求参数、JSON 指针或简单 CSS 选择器。
 */
public record FeedAdapterDto(String method,
    String format,
    boolean dsmParameters,
    Map<String, String> parameters,
    Map<String, String> headers,
    String rows,
    Map<String, String> fields,
    int timeoutMillis,
    int retries) {}
