package com.morningtider.spk.repository.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.repository.vo.DsmDeviceAcceptanceSourceVo;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 按已登记设备签发限时验收源，不改变设备上的套件或平台公开发布状态。
 */
@RestController
@RequestMapping("/api/admin/repository")
public class DsmDeviceAcceptanceController {

    private static final String DEVICE =
        "/devices/{deviceId}/packages/{packageId}/acceptance";
    private static final String ID = "[a-zA-Z0-9_.-]{1,128}";

    @Resource
    private DsmAcceptanceSourceService sources;

    /**
     * 查询一份套件全部已生效的设备验收源。
     *
     * @param packageId 套件标识
     * @return 验收目标及制品列表
     */
    @GetMapping("/packages/{packageId}/acceptance")
    public Result<List<DsmDeviceAcceptanceSourceVo>> list(@PathVariable @Pattern(regexp = ID) String packageId) {
        return ResultUtils.success(sources
                .deviceSources(packageId, null)
                .stream()
                .map(DsmDeviceAcceptanceSourceVo::from)
                .toList());
    }

    /**
     * 查询指定设备和套件的当前验收地址状态。
     *
     * @param deviceId 设备标识
     * @param packageId 套件标识
     * @return 验收目标和制品，未签发或失效时为空
     */
    @GetMapping(DEVICE)
    public Result<DsmDeviceAcceptanceSourceVo> status(@PathVariable @Pattern(regexp = ID) String deviceId,
        @PathVariable @Pattern(regexp = ID) String packageId) {
        return ResultUtils.success(sources
                .deviceSources(packageId, deviceId)
                .stream()
                .findFirst()
                .map(DsmDeviceAcceptanceSourceVo::from)
                .orElse(null));
    }

    /**
     * 签发新地址或切换原地址提供的版本。令牌是访问凭据，不证明请求来自指定物理设备。
     *
     * @param deviceId 设备标识
     * @param packageId 套件标识
     * @param artifactId 待验收的制品
     * @param create 是否重新签发
     * @return 当前有效的验收版本
     */
    @PutMapping(DEVICE)
    public Result<DsmDeviceAcceptanceSourceVo> select(@PathVariable @Pattern(regexp = ID) String deviceId,
        @PathVariable @Pattern(regexp = ID) String packageId,
        @RequestParam String artifactId,
        @RequestParam(defaultValue = "false") boolean create) {
        return ResultUtils.success(DsmDeviceAcceptanceSourceVo.from(sources.selectDevice(deviceId, packageId, artifactId, create)));
    }

    /**
     * 仅撤销此设备的指定套件地址。
     *
     * @param deviceId 设备标识
     * @param packageId 套件标识
     * @return 操作结果
     */
    @DeleteMapping(DEVICE)
    public Result<Void> revoke(@PathVariable @Pattern(regexp = ID) String deviceId,
        @PathVariable @Pattern(regexp = ID) String packageId) {
        sources.revokeDevice(deviceId, packageId);
        return ResultUtils.success();
    }
}
