package com.morningtider.spk.channel.service;

import com.morningtider.spk.channel.component.ChannelAccess.Verified;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.RequestTarget;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;

/**
 * DSM 通过私有订阅地址读取唯一获授权的制品。
 */
public interface ChannelSourceService {
    /**
     * 根据令牌、DSM 声明和设备快照生成目录。
     *
     * @param token 订阅凭据
     * @param certificate 请求所属的已验证设备证书指纹，未提供时为空
     * @param target DSM 请求参数
     * @param language DSM 界面语言
     * @param updateChannel DSM 原生升级渠道
     * @return 仅包含订阅套件的目录
     */
    DsmRepositoryVo catalog(String token,
        RequestTarget target,
        String language,
        String updateChannel,
        String certificate);

    /**
     * 核对令牌、制品和下载参数，读取可下载的文件。
     *
     * @param token 订阅凭据
     * @param certificate 请求所属的已验证设备证书指纹，未提供时为空
     * @param artifactId 请求的安装包
     * @param target DSM 可选参数
     * @return 已复核制品及文件
     */
    Verified download(String token,
        String artifactId,
        RequestTarget target,
        String certificate);
}
