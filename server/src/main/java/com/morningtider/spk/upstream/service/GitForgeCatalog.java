package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import java.util.List;

/** 发行协议只在安装授权的 HTTPS 主机内切换。 */
public interface GitForgeCatalog {
    /** 返回部署允许的上游和正在使用的协议。 */
    List<ForgeOriginDto> origins();
    /** 检查来源是否获准并返回选定的协议。 */
    ForgeOriginDto resolve(String origin);
    /** 按配置修订切换自托管服务的发行协议。 */
    ForgeOriginDto update(ForgeOriginDto request);
}
