package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.mapper.DependencyMirrorMapper.Binding;
import com.morningtider.spk.platform.vo.MirrorRequest;
import java.util.List;

/**
 * 单独保护锁文件镜像的凭据。
 */
public interface DependencyMirrorService {
    /** 获取受管镜像快照。 */
    List<Binding> bindings();
    /** 登记镜像或轮换指定目标的令牌。 */
    void write(MirrorRequest request, String operator);
    /** 移除当前未引用的镜像。 */
    void remove(MirrorRequest request);
    /** 仅在实际请求目标时解密。 */
    String token(Binding item);
    /** 判断是否具备凭据加密条件。 */
    boolean canEncrypt();
}
