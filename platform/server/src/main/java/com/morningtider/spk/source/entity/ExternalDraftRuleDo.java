package com.morningtider.spk.source.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 管理员已确认再分发权限的自动草稿规则。
 */
@Data
@TableName("spk_external_source_draft_rules")
public class ExternalDraftRuleDo {

    private String id;
    private String sourceId;
    private String sourceUrl;
    private String packageId;
    private String arch;
    private boolean useDownloadToken;
    private String lastVersion;
    private String lastMd5;
}
