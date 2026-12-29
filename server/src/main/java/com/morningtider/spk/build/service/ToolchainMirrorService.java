package com.morningtider.spk.build.service;

import com.morningtider.spk.build.vo.ToolchainMirrorVo.Remove;
import com.morningtider.spk.build.vo.ToolchainMirrorVo.Save;

/**
 * 维护工具版本目录候选。登记不连接远端，启用另行核验。
 */
public interface ToolchainMirrorService {
    /**
     * 新增或更新未启用的站点。
     *
     * @param request 表单及上次读取的修订
     * @param actor 管理员账号
     */
    void save(Save request, String actor);

    /**
     * 移除未启用的站点。
     *
     * @param request 站点标识及修订
     */
    void remove(Remove request);
}
