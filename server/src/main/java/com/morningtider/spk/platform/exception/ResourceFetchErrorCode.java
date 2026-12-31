package com.morningtider.spk.platform.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 资源拉取策略的参数和继承错误。
 */
@Getter
@AllArgsConstructor
public enum ResourceFetchErrorCode implements ServiceCode {
    DEPENDENCY_SOURCE_INVALID("0090191",
        HttpStatus.BAD_REQUEST,
        "请核对依赖源、代理授权与顺序，每组最多 8 个不同出口，Maven 主源和独立校验源须使用不同主机"),
    DEPENDENCY_SOURCE_STALE("0090192",
        HttpStatus.CONFLICT,
        "依赖源授权目录或策略已更新，请刷新页面后重新核对并保存"),
    DEPENDENCY_SOURCE_CONFIG("0090193",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "请核对部署的依赖源目录和策略"),
    DEPENDENCY_CATALOG_INVALID("0090194",
        HttpStatus.BAD_REQUEST,
        "请核对依赖源标识、生态、HTTPS 地址及凭据要求。内置项仅可启停，自定义项最多 128 个，完整目录限 64 KiB"),
    DEPENDENCY_CATALOG_IN_USE("0090195",
        HttpStatus.CONFLICT,
        "依赖源仍在使用，请先从下载顺序中移除并保存，再修改、停用或删除"),
    DEPENDENCY_CATALOG_STORAGE("0090196",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "请检查依赖源目录记录、共享文件权限及完整性"),
    DEPENDENCY_CATALOG_REQUIRED("0090197",
        HttpStatus.BAD_REQUEST,
        "配置 NuGet 包文件出口前，请先启用共享目录并保存依赖源清单"),
    DEPENDENCY_TIMEOUT_INVALID("0090198",
        HttpStatus.BAD_REQUEST,
        "检测时限须为整数，连接 1 至 30 秒，文件 5 至 300 秒且不得小于连接时限"),
    DEPENDENCY_TIMEOUT_STALE("0090199",
        HttpStatus.CONFLICT,
        "该生态的检测时限已更新，请重新加载后保存"),
    DEPENDENCY_CHECK_BUSY("0090200",
        HttpStatus.TOO_MANY_REQUESTS,
        "正在验证的依赖源过多，请稍后重试"),
    DEPENDENCY_CHECK_EXPIRED("0090201",
        HttpStatus.NOT_FOUND,
        "未找到本次验证或结果已过期，请重新验证"),
    SCOPE_INVALID("0090006",
        HttpStatus.BAD_REQUEST,
        "请指定有效的项目，节点必须属于项目"),
    SCOPE_MISSING("0090007",
        HttpStatus.NOT_FOUND,
        "项目不存在，或流水线尚未保存该构建或脚本节点"),
    TIME_INVALID("0090008",
        HttpStatus.BAD_REQUEST,
        "低速等待不能超过 Git 时限，启用归档时两个时限合计不能超过 1020 秒"),
    CHILD_CONFLICT("0090009",
        HttpStatus.CONFLICT,
        "调整后会使下级策略的低速等待或归档时限超出预算，请先调整项目或节点的时限"),
    POLICY_INVALID("0090010",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "已保存的资源拉取设置无法解析");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
