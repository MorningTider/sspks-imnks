package com.morningtider.spk.channel.controller;

import com.morningtider.spk.artifact.component.SpkDownloadStatisticsFilter;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.channel.component.ChannelAccess.Verified;
import com.morningtider.spk.channel.component.ChannelClientIdentity;
import com.morningtider.spk.channel.exception.ChannelErrorCode;
import com.morningtider.spk.channel.exception.ChannelException;
import com.morningtider.spk.channel.service.ChannelSourceService;
import com.morningtider.spk.common.component.FileDownloadResponse;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.RequestTarget;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 独立的 DSM 私有订阅入口，只支持读目录、读包和读图标。
 */
@RestController
@RequestMapping("/api/public/channels/{token}")
public class ChannelSourceController {

    @Resource
    private ChannelSourceService channels;

    @Resource
    private FileDownloadResponse downloads;

    @Resource
    private ChannelClientIdentity identity;

    /**
     * DSM 通过 GET 或 POST 读取可更新目录。
     *
     * @param token 私有订阅凭据
     * @param request 请求信息
     * @param language 界面语言
     * @param channel DSM 原生更新渠道
     * @return DSM 目录
     */
    @RequestMapping(path = { "", "/" },
        method = { RequestMethod.GET, RequestMethod.POST })
    public DsmRepositoryVo catalog(@PathVariable String token,
        HttpServletRequest request,
        @RequestParam(defaultValue = "") String language,
        @RequestParam(name = "package_update_channel",
            defaultValue = "stable") String channel) {
        return channels.catalog(token,
            target(request),
            language,
            channel,
            identity.certificate(request));
    }

    /**
     * 下载当前版本。分段下载每次重新校验权限。
     *
     * @param token 私有订阅凭据
     * @param id 制品标识
     * @param request 下载及分段请求
     * @return 已授权文件响应
     * @throws IOException 无法读取文件长度
     */
    @GetMapping("/downloads/{id}.spk")
    public ResponseEntity<?> download(@PathVariable String token,
        @PathVariable String id,
        HttpServletRequest request) throws IOException {
        Verified file = channels.download(token,
            id,
            target(request),
            identity.certificate(request));
        request.setAttribute(SpkDownloadStatisticsFilter.ARTIFACT_ID_ATTRIBUTE,
            id);
        return downloads.create(file.path(),
            file.item().getPackageId() +
                "_" +
                file.item().getVersion() +
                ".spk",
            file.item().getSha256(),
            request);
    }

    /**
     * 仅允许读取当前版本的套件图标。
     *
     * @param token 私有订阅凭据
     * @param id 制品标识
     * @param request 下载请求
     * @return 套件图标
     * @throws IOException 安装包不可读
     */
    @GetMapping("/downloads/{id}/icon.png")
    public ResponseEntity<byte[]> icon(@PathVariable String token,
        @PathVariable String id,
        HttpServletRequest request) throws IOException {
        byte[] bytes = SpkInspector.readIcon(channels
                .download(token,
                    id,
                    target(request),
                    identity.certificate(request))
                .path());
        if (bytes == null) throw new ChannelException(ChannelErrorCode.DENIED);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(bytes);
    }

    private RequestTarget target(HttpServletRequest request) {
        String unique = value(request, "unique");
        return new RequestTarget(unique == null ? null : unique.replace(' ', '+'),
            value(request, "arch"),
            value(request, "major"),
            value(request, "minor"),
            value(request, "build"));
    }

    private String value(HttpServletRequest request, String field) {
        String[] values = request.getParameterValues(field);
        if (values == null) return null;
        if (values.length != 1) throw new ChannelException(ChannelErrorCode.DENIED);
        return values[0];
    }
}
