package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.WorkerPoolDto;
import com.morningtider.spk.build.dto.WorkerPoolDto.Policy;
import com.morningtider.spk.build.dto.WorkerPoolDto.Report;
import java.util.List;

/** 主机管理与执行身份生命周期。 */
public interface WorkerPoolService {
    /** 查看所有已接入主机。 */
    List<WorkerPoolDto> list();
    /** 保存主机在线策略，拒绝覆盖其他修改。 */
    Policy save(String pool, Policy policy, String actor);
    /** 根据主机实测进程、资源及队列需求返回目标身份。 */
    WorkerPoolDto.Plan reconcile(String pool, Report report);
    /** 为新创建的身份绑定主机本地生成的一次性凭证。 */
    void provision(String pool, String hostId, String name, String password);
}
