package com.morningtider.spk.upstream.dto;

/** 部署已授权的来源、该来源的发行协议与配置修订。 */
public record ForgeOriginDto(String origin, String provider, long revision) {}
