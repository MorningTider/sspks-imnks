package com.morningtider.spk.build.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.morningtider.spk.build.dto.BuildInfoParameterDto;
import com.morningtider.spk.build.entity.BuildInfoParameterDo;
import java.util.List;

/**
 * 提供组包节点的 INFO 参数说明。
 */
public interface BuildInfoParameterService
    extends IService<BuildInfoParameterDo>
{
    /**
     * 读取当前字典中的全部参数。
     *
     * @return 按展示顺序排列的字段说明
     */
    public List<BuildInfoParameterDto> listParameters();
}
