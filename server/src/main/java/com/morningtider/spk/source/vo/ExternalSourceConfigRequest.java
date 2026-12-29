package com.morningtider.spk.source.vo;

import lombok.Getter;

/**
 * 保存第三方套件源，目录令牌仅用于写入。
 */
@Getter
public class ExternalSourceConfigRequest {

    private String name;
    private String url;
    private String firmware;
    private String model;
    private String token;
}
