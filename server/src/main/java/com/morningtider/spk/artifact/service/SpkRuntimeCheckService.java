package com.morningtider.spk.artifact.service;

import com.morningtider.spk.artifact.dto.SpkRuntimeCheckDto;
import com.morningtider.spk.artifact.dto.SpkRuntimeCheckInputDto;
import java.util.List;

/**
 * 登记和查询人工实机验证。
 */
public interface SpkRuntimeCheckService {
    /**
     * 查询指定产物的实机验证记录。
     *
     * @param id 产物标识
     * @return 最新的记录
     */
    List<SpkRuntimeCheckDto> list(String id);

    /**
     * 核对产物内容并登记实机验证。
     *
     * @param id 产物标识
     * @param input 验证信息及操作者
     * @return 保存的验证记录
     */
    SpkRuntimeCheckDto record(String id, SpkRuntimeCheckInputDto input);
}
