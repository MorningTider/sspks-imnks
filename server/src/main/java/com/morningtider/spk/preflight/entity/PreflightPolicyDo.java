package com.morningtider.spk.preflight.entity;

import lombok.Data;

/** 首次入库对应的构建修订。不能用后来提交的同摘要任务替代。 */
@Data
public class PreflightPolicyDo {

    private String kind;
    private String revisionId;
    private String paths;
    private Integer healthPort;
    private String healthPath;
    private String rulesJson;
}
