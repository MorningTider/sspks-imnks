package com.morningtider.spk.device.controller;

import com.morningtider.spk.acceptance.execution.AgentBridge;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.device.component.DeviceResourceHistory;
import com.morningtider.spk.device.dto.DeviceAgentPairDto;
import com.morningtider.spk.device.dto.DeviceAgentStatusDto;
import com.morningtider.spk.device.dto.DeviceCollectorDto;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.dto.DeviceResourceSampleDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.device.service.DeviceSupplyService;
import com.morningtider.spk.device.vo.DeviceAgentPairVo;
import com.morningtider.spk.device.vo.DeviceAgentStatusVo;
import com.morningtider.spk.device.vo.DeviceCollectorVo;
import com.morningtider.spk.device.vo.DevicePackageVo;
import com.morningtider.spk.device.vo.DeviceProbeVo;
import com.morningtider.spk.device.vo.DeviceRequest;
import com.morningtider.spk.device.vo.DeviceSnapshotVo;
import com.morningtider.spk.device.vo.DeviceSupplyVo;
import com.morningtider.spk.device.vo.DeviceTrustRequest;
import com.morningtider.spk.device.vo.DeviceVo;
import com.morningtider.spk.terminal.vo.TerminalVo;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供管理员配置 NAS、部署 Agent 和触发只读采集。所有响应只映射脱敏数据。
 */
@RestController
@RequestMapping("/api/admin/devices")
public class DeviceController {

    @Resource
    private DeviceService devices;

    @Resource
    private DeviceResourceHistory resources;

    @Resource
    private DeviceAgentService agents;

    @Resource
    private AgentBridge bridge;

    @Resource
    private DeviceSupplyService supply;

    /**
     * 预览设备供源及使用现有历史回退入口的全局影响。
     *
     * @param id 设备标识
     * @param artifactId 历史制品标识
     * @param deviceTarget 为真时按该设备的机型和固件选择回退范围
     * @return 仅基于本地正式源和最近快照的预测
     */
    @GetMapping("/{id}/supply-preview/{artifactId}")
    public Result<DeviceSupplyVo> supplyPreview(@PathVariable String id,
        @PathVariable String artifactId,
        @RequestParam(defaultValue = "false") boolean deviceTarget) {
        return ResultUtils.success(DeviceSupplyVo.from(deviceTarget
                    ? supply.devicePreview(id, artifactId)
                    : supply.preview(id, artifactId)));
    }

    /**
     * 按已确认设备目标切换全局供源，不触发设备操作。
     *
     * @param id 已登记设备
     * @param artifactId 旧版制品
     * @param confirmation 管理员预览的变更标识
     * @param principal 已认证的管理员
     * @return 操作结果
     */
    @PostMapping("/{id}/supply-rollback/{artifactId}")
    public Result<Void> rollbackSupply(@PathVariable String id,
        @PathVariable String artifactId,
        @RequestParam String confirmation,
        Principal principal) {
        supply.rollback(id, artifactId, confirmation, principal.getName());
        return ResultUtils.success();
    }

    /**
     * 读取设备上报状态。
     *
     * @param id 设备标识
     * @return 配对状态、能力及最近心跳
     */
    @GetMapping("/{id}/agent")
    public Result<DeviceAgentStatusVo> agentStatus(@PathVariable String id) {
        return agentView(agents.status(id));
    }

    /**
     * 只读核对配置 Agent 所需的 Python、家目录及目录权限。
     *
     * @param id 设备标识
     * @return 检查成功时不返回设备路径或配对数据
     */
    @PostMapping("/{id}/agent/check")
    public Result<Void> agentCheck(@PathVariable String id) {
        devices.checkAgent(id);
        return ResultUtils.success();
    }

    /**
     * 管理员重新认证后，通过 SSH 配置或重启本机采集程序。
     *
     * @param id 设备标识
     * @param request 目标设备与本次授权
     * @param actor 当前工作台账号
     * @param repairEmpty 首次安装时是否允许收紧已有空目录的权限
     * @return 收到新快照后的 Agent 状态
     */
    @PostMapping("/{id}/agent/setup")
    public Result<DeviceAgentStatusVo> agentSetup(@PathVariable String id,
        @RequestBody TerminalVo.Open request,
        Principal actor,
        @RequestParam(defaultValue = "false") boolean repairEmpty) {
        return agentView(agents.setup(id,
                actor.getName(),
                request.authorization(),
                repairEmpty));
    }

    /**
     * 核对受管 Agent 的采集脚本，不发起升级。
     *
     * @param id 设备标识
     * @param request 已确认的设备和本次管理员授权
     * @param actor 当前工作台账号
     * @return 比对结果
     */
    @PostMapping("/{id}/agent/collector/check")
    public Result<DeviceCollectorVo> checkCollector(@PathVariable String id,
        @RequestBody TerminalVo.Open request,
        Principal actor) {
        return collectorView(agents.collector(id,
                actor.getName(),
                request.authorization(),
                false));
    }

    /**
     * 通过受信连接将在线 Agent 的采集脚本升级到本平台版本。
     *
     * @param id 设备标识
     * @param request 已确认的设备和本次管理员授权
     * @param actor 当前工作台账号
     * @return 经回连验证的结果或版本一致状态
     */
    @PostMapping("/{id}/agent/collector/upgrade")
    public Result<DeviceCollectorVo> upgradeCollector(@PathVariable String id,
        @RequestBody TerminalVo.Open request,
        Principal actor) {
        return collectorView(agents.collector(id, actor.getName(), request.authorization(), true));
    }

    private Result<DeviceCollectorVo> collectorView(DeviceCollectorDto result) {
        return ResultUtils.success(new DeviceCollectorVo(result.state().name(),
                result.sha256(),
                result.snapshotAt()));
    }

    private Result<DeviceAgentStatusVo> agentView(DeviceAgentStatusDto a) {
        return ResultUtils.success(new DeviceAgentStatusVo(a.paired(),
                a.online(),
                a.capabilities(),
                a.lastSeenAt(),
                a.snapshotAt(),
                a.expiresAt(),
                a.pairedAt(),
                a.rotatedAt()));
    }

    /**
     * 签发只显示一次的短时配对码。
     *
     * @param id 设备标识
     * @return 配对码及到期时间
     */
    @PostMapping("/{id}/agent/pair")
    public Result<DeviceAgentPairVo> agentPair(@PathVariable String id) {
        DeviceAgentPairDto pair = agents.issue(id);
        return ResultUtils.success(new DeviceAgentPairVo(pair.code(), pair.expiresAt()));
    }

    /**
     * 主动使用 Agent 上报的有效快照。
     *
     * @param id 设备标识
     * @return 最新设备状态
     */
    @PostMapping("/{id}/agent/sync")
    public Result<DeviceVo> agentSync(@PathVariable String id) {
        return ResultUtils.success(view(agents.sync(id)));
    }

    /**
     * 取消配对，立即撤销设备上报凭证。
     *
     * @param id 设备标识
     * @return 操作结果
     */
    @DeleteMapping("/{id}/agent")
    public Result<Void> agentRevoke(@PathVariable String id) {
        agents.revoke(id);
        return ResultUtils.success();
    }

    /**
     * 获取设备列表。
     *
     * @return 设备及最新快照
     */
    @GetMapping
    public Result<List<DeviceVo>> list() {
        return ResultUtils.success(devices.list().stream().map(this::view).toList());
    }

    /**
     * 读取单台设备已采用的清单，不发起采集或切换采集通道。
     *
     * @param id 设备标识
     * @return 脱敏设备信息及已采用清单的近期资源读数
     */
    @GetMapping("/{id}")
    public Result<DeviceVo> detail(@PathVariable String id) {
        DeviceDto device = devices.get(id);
        return ResultUtils.success(view(device, resources.recent(device)));
    }

    /**
     * 登记一台设备。
     *
     * @param request 设备配置
     * @return 保存的设备
     */
    @PostMapping
    public Result<DeviceVo> create(@RequestBody DeviceRequest request) {
        return ResultUtils.success(view(devices.save(null, input(request))));
    }

    /**
     * 编辑或停用设备。
     *
     * @param id 设备标识
     * @param request 设备配置
     * @return 保存的设备
     */
    @PutMapping("/{id}")
    public Result<DeviceVo> update(@PathVariable String id,
        @RequestBody DeviceRequest request) {
        return ResultUtils.success(view(devices.save(id, input(request))));
    }

    /**
     * 删除设备及平台保存的连接信息。
     *
     * @param id 设备标识
     * @return 执行结果
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        devices.delete(id);
        return ResultUtils.success();
    }

    /**
     * 读取当前连接的主机指纹。
     *
     * @param id 设备标识
     * @return SSH 握手结果
     */
    @PostMapping("/{id}/probe")
    public Result<DeviceProbeVo> probe(@PathVariable String id) {
        DeviceProbeDto result = devices.probe(id);
        return ResultUtils.success(new DeviceProbeVo(result.host(),
                result.fingerprint(),
                result.elapsedMs(),
                result.trusted()));
    }

    /**
     * 确认管理员已核对的指纹。
     *
     * @param id 设备标识
     * @param request 核对值
     * @return 绑定后的设备
     */
    @PutMapping("/{id}/trust")
    public Result<DeviceVo> trust(@PathVariable String id,
        @RequestBody DeviceTrustRequest request) {
        return ResultUtils.success(view(devices.trust(id, request.fingerprint())));
    }

    /**
     * 以只读方式刷新设备。
     *
     * @param id 设备标识
     * @return 刷新结果及最近一次成功快照
     */
    @PostMapping("/{id}/sync")
    public Result<DeviceVo> sync(@PathVariable String id) {
        return ResultUtils.success(view(devices.sync(id)));
    }

    private DeviceInputDto input(DeviceRequest r) {
        return new DeviceInputDto(r.name(),
            r.environment(),
            r.groupName(),
            r.host(),
            r.fallbackHost(),
            r.port(),
            r.username(),
            r.authType(),
            r.timeoutSeconds(),
            r.enabled(),
            r.syncMinutes(),
            r.secret());
    }

    private DeviceVo view(DeviceDto d) {
        return view(d, List.of());
    }

    private DeviceVo view(DeviceDto d, List<DeviceResourceSampleDto> trend) {
        DeviceSnapshotDto s = d.snapshot();
        DeviceSnapshotVo snapshot =
            s == null
                ? null
                : new DeviceSnapshotVo(s.model(),
                      s.architecture(),
                      s.dsmVersion(),
                      s.freeBytes(),
                      s.ports(),
                      s
                          .packages()
                          .stream()
                          .map(p ->
                              new DevicePackageVo(p.packageId(),
                                  p.name(),
                                  p.version(),
                                  p.status(),
                                  p.ports()))
                          .toList(),
                      s.source(),
                      d.enabled() && d.lastAttemptAt() != null
                          ? s.resources()
                          : null);
        return new DeviceVo(d.id(),
            d.name(),
            d.environment(),
            d.groupName(),
            d.host(),
            d.fallbackHost(),
            d.port(),
            d.username(),
            d.authType(),
            d.timeoutSeconds(),
            d.enabled(),
            d.syncMinutes(),
            d.credentialConfigured(),
            d.fingerprint(),
            d.lastSyncAt(),
            d.lastAttemptAt(),
            d.status(),
            d.error(),
            d.connectedHost(),
            d.elapsedMs(),
            "TEST".equals(d.environment()) && bridge.selected(d.id())
                ? agents.status(d.id()).paired()
                    ? "AGENT"
                    : "UNPAIRED"
                : "SSH",
            snapshot,
            trend);
    }
}
