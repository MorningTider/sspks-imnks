package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkRuntimeCheckDto;
import com.morningtider.spk.artifact.dto.SpkRuntimeCheckInputDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkRuntimeCheckService;
import com.morningtider.spk.artifact.vo.SpkRuntimeCheckRequest;
import com.morningtider.spk.artifact.vo.SpkRuntimeCheckVo;
import com.morningtider.spk.common.component.FileDownloadResponse;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.Principal;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员下载实机测试包及登记验证结果。
 */
@RestController
@RequestMapping("/api/admin/packages/{id}/runtime-checks")
public class SpkRuntimeCheckController {

    @Resource
    private PackageStore packages;

    @Resource
    private SpkRuntimeCheckService checks;

    @Resource
    private FileDownloadResponse downloads;

    /**
     * 下载指定产物供 NAS 手动验证。
     *
     * @param id 产物标识
     * @param request 当前下载请求
     * @return 私有下载响应
     * @throws IOException 无法读取文件长度
     */
    @GetMapping("/file")
    public ResponseEntity<?> download(@PathVariable String id,
        HttpServletRequest request) throws IOException {
        SpkArtifactDto artifact = packages.find(id, false);
        ResponseEntity<?> response = downloads.create(packages.verificationFile(id),
            artifact.getPackageId() + "-" + artifact.getVersion() + ".spk",
            artifact.getSha256(),
            request);
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.setCacheControl(CacheControl.noStore());
        return new ResponseEntity<>(response.getBody(),
            headers,
            response.getStatusCode());
    }

    /**
     * 查询人工验证记录。
     *
     * @param id 产物标识
     * @return 最近的验证记录
     */
    @GetMapping
    public Result<List<SpkRuntimeCheckVo>> list(@PathVariable String id) {
        return ResultUtils.success(checks.list(id).stream().map(this::toVo).toList());
    }

    /**
     * 登记一次人工实机验证。
     *
     * @param id 产物标识
     * @param request 操作者提交的实机结果
     * @param principal 当前管理员
     * @return 新增记录
     */
    @PostMapping
    public Result<SpkRuntimeCheckVo> record(@PathVariable String id,
        @RequestBody SpkRuntimeCheckRequest request,
        Principal principal) {
        return ResultUtils.success(toVo(checks.record(id,
                    new SpkRuntimeCheckInputDto(request.sha256(),
                        request.firmware(),
                        request.result(),
                        request.notes(),
                        principal.getName(),
                        request.deviceId(),
                        request.sampledAt()))));
    }

    private SpkRuntimeCheckVo toVo(SpkRuntimeCheckDto dto) {
        return new SpkRuntimeCheckVo(dto.sha256(),
            dto.firmware(),
            dto.result(),
            dto.notes(),
            dto.actor(),
            dto.checkedAt(),
            dto.deviceId(),
            dto.model(),
            dto.architecture(),
            dto.sampledAt(),
            dto.installedVersion(),
            dto.packageStatus(),
            dto.channel());
    }
}
