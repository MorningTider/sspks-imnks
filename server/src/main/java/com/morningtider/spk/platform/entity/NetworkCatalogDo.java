package com.morningtider.spk.platform.entity;

/**
 * 数据库权威快照，保留原始 UTF-8 JSON 对应的摘要。
 */
public record NetworkCatalogDo(long revision, String digest, String content) {}
