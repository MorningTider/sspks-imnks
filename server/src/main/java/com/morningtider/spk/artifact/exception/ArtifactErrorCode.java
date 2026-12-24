package com.morningtider.spk.artifact.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 安装包模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum ArtifactErrorCode implements ServiceCode {
    SPK_READ_FAILED("0010001",
        HttpStatus.BAD_REQUEST,
        "安装包读取或格式检查失败"),
    SPK_VERSION_CONFLICT("0010002",
        HttpStatus.CONFLICT,
        "同版本同架构存在不同内容，请增加构建修订号"),
    SPK_NOT_FOUND("0010003", HttpStatus.NOT_FOUND, "安装包不存在"),
    SPK_STATE_CONFLICT("0010004",
        HttpStatus.CONFLICT,
        "安装包状态已变更，请刷新后重试"),
    SPK_METADATA_UNAVAILABLE("0010005",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "无法读取安装包兼容信息"),
    SPK_CATEGORY_INVALID("0010006",
        HttpStatus.BAD_REQUEST,
        "套件分类最多 40 个字符且不能包含控制字符"),
    SPK_RETENTION_INVALID("0010007",
        HttpStatus.BAD_REQUEST,
        "草稿保留天数须在 1 至 3650 之间"),
    SPK_ARCHIVED("0010008",
        HttpStatus.CONFLICT,
        "相同安装包已归档，请先恢复草稿"),
    SPK_RESTORE_EXPIRED("0010009", HttpStatus.CONFLICT, "草稿恢复期已结束"),
    SPK_PURGE_INELIGIBLE("0010010",
        HttpStatus.CONFLICT,
        "套件仍在恢复期内、已被引用或无法清理"),
    SPK_PURGE_FAILED("0010011",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "清理安装包文件失败，可重试"),
    SPK_RECOVERY_WINDOW_INVALID("0010012",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "归档恢复天数须在 1 至 3650 之间"),
    SPK_REVIEW_REQUIRED("0010013",
        HttpStatus.CONFLICT,
        "草稿须先通过审核才能发布"),
    SPK_REVIEW_FILE_INVALID("0010014",
        HttpStatus.CONFLICT,
        "安装包文件缺失或与上传时的摘要不一致"),
    SPK_BUILD_VERSION_MISMATCH("0010015",
        HttpStatus.CONFLICT,
        "安装包版本与构建任务不一致"),
    SPK_RUNTIME_CHECK_INVALID("0010016",
        HttpStatus.BAD_REQUEST,
        "请填写有效的 DSM 构建号、验证结果和实机记录"),
    SPK_RUNTIME_CHECK_DIGEST_CHANGED("0010017",
        HttpStatus.CONFLICT,
        "验证记录的 SHA-256 与安装包不一致"),
    SPK_PRIVATE_PACKAGE("0010018",
        HttpStatus.CONFLICT,
        "此套件仅供管理员验收，当前部署禁止公开发布"),
    SPK_ROLLBACK_INVALID("0010019",
        HttpStatus.CONFLICT,
        "请确认当前供源版本，并选择已审核、兼容 DS920+ 的更旧版本"),
    SPK_PAGE_INVALID("0010020",
        HttpStatus.BAD_REQUEST,
        "页码、每页数量或审批队列无效"),
    SPK_BUILD_INFO_MISMATCH("0010021",
        HttpStatus.CONFLICT,
        "安装包 INFO 与已审批的流水线修订不一致"),
    SPK_ACCEPTANCE_SOURCE_INVALID("0010022",
        HttpStatus.CONFLICT,
        "验收源地址未配置，或所选安装包不适合在 DS920+ 上验收"),
    SPK_ACCEPTANCE_SOURCE_EXPIRED("0010023",
        HttpStatus.CONFLICT,
        "验收地址已失效，请生成新地址"),
    SPK_DSM_CATEGORY_INVALID("0010025",
        HttpStatus.BAD_REQUEST,
        "请选择 DSM 套件中心支持的分类"),
    SPK_DELETE_INELIGIBLE("0010024",
        HttpStatus.CONFLICT,
        "安装包正在被流水线使用，或当前状态不允许删除。已发布的版本请先下架");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
