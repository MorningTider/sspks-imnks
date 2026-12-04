package com.morningtider.spk.build.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 构建任务模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum BuildErrorCode implements ServiceCode {
    BUILD_INPUT("0040001",
        HttpStatus.BAD_REQUEST,
        "请提供已保存的项目、完整提交和固定镜像摘要"),
    BUILD_CANDIDATE_CHANGED("0040002",
        HttpStatus.CONFLICT,
        "项目候选已变化或尚未检测"),
    BUILD_LEASE_LOST("0040003", HttpStatus.CONFLICT, "构建任务租约已失效"),
    BUILD_TASK_NOT_FOUND("0040004", HttpStatus.NOT_FOUND, "构建任务不存在"),
    BUILD_RETRY_CONFLICT("0040005",
        HttpStatus.CONFLICT,
        "只有失败、超时或已取消的构建任务可以重试"),
    BUILD_CANCEL_CONFLICT("0040006",
        HttpStatus.CONFLICT,
        "只能取消排队或正在运行的构建任务"),
    BUILD_RECIPE_DIGEST_INVALID("0040007",
        HttpStatus.BAD_REQUEST,
        "构建配方摘要格式无效"),
    BUILD_FAILURE_STAGE_INVALID("0040008",
        HttpStatus.BAD_REQUEST,
        "构建失败阶段无效"),
    BUILD_PIPELINE_INVALID("0040009",
        HttpStatus.BAD_REQUEST,
        "构建流水线配置无效"),
    BUILD_PIPELINE_NOT_FOUND("0040010",
        HttpStatus.NOT_FOUND,
        "项目或流水线修订不存在"),
    BUILD_PIPELINE_APPROVAL_REQUIRED("0040011",
        HttpStatus.CONFLICT,
        "请选择该项目已审批的流水线修订"),
    BUILD_PACKAGE_VERSION_INVALID("0040012",
        HttpStatus.BAD_REQUEST,
        "SPK 版本格式无效"),
    BUILD_DSM_INFO_REQUIRED("0040013",
        HttpStatus.BAD_REQUEST,
        "套件 INFO 需填写 description、maintainer 和不低于 7.0-40000 的 os_min_ver"),
    BUILD_PACKAGE_VERSION_BUSY("0040014",
        HttpStatus.CONFLICT,
        "该项目的 SPK 版本已有任务排队或正在构建"),
    BUILD_PHASE_TRACE_INVALID("0040015",
        HttpStatus.BAD_REQUEST,
        "构建阶段时间线无效"),
    BUILD_IMAGE_EVIDENCE_INVALID("0040016",
        HttpStatus.BAD_REQUEST,
        "实际镜像 ID 或平台信息无效"),
    BUILD_AUTOMATION_INVALID("0040017",
        HttpStatus.BAD_REQUEST,
        "自动构建版本或修订号无效"),
    BUILD_AUTOMATION_PUBLISH_INVALID("0040018",
        HttpStatus.BAD_REQUEST,
        "自动发布需要有效的 DSM 构建号和再分发授权"),
    BUILD_COMPOSE_CONFIGURATION_REQUIRED("0040019",
        HttpStatus.BAD_REQUEST,
        "Compose 流水线要求项目允许容器运行、提供 Compose 文件，并声明 ContainerManager>=1432 依赖"),
    BUILD_NATIVE_CONTAINER_DEPENDENCY("0040020",
        HttpStatus.BAD_REQUEST,
        "原生 SPK 的 INFO 不可依赖 Docker 或 Container Manager"),
    BUILD_APPLICATION_VERSION_INVALID("0040021",
        HttpStatus.BAD_REQUEST,
        "应用版本须为 1 至 128 个字母、数字或版本分隔符"),
    BUILD_APPLICATION_VERSION_FIXED("0040022",
        HttpStatus.CONFLICT,
        "已有相同构建输入的任务，请查看该任务保存的应用版本"),
    BUILD_HISTORY_FILTER_INVALID("0040023",
        HttpStatus.BAD_REQUEST,
        "构建历史的页码、项目或状态筛选无效"),
    BUILD_LOG_ARCHIVE_INVALID("0040024",
        HttpStatus.BAD_REQUEST,
        "构建日志归档格式无效或超出大小上限"),
    BUILD_LOG_ARCHIVE_NOT_FOUND("0040025",
        HttpStatus.NOT_FOUND,
        "未找到该次构建的日志归档"),
    BUILD_IMAGE_REFERENCE_FORBIDDEN("0040026",
        HttpStatus.BAD_REQUEST,
        "请输入允许的镜像仓库地址及完整 SHA-256 摘要");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
