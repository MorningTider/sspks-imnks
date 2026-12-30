package com.morningtider.spk.build.service;

import com.morningtider.spk.build.vo.BuildImageLifecycleVo;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Command;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Reply;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Request;

/** 核对镜像引用和受管池现场证据，不直接操作宿主机。 */
public interface BuildImageLifecycleService {
    /** 只读预览全部镜像保护理由和各项目用量。 */
    BuildImageLifecycleVo overview();
    /** 复核管理员选定的镜像，置入单次回收队列。 */
    Reply reclaim(Request request, String actor);
    /** 在管理身份已完成主机绑定校验后接收可选采样和回执。 */
    Command report(String pool, String host, String inventory, String result);
}
