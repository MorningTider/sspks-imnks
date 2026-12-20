package com.morningtider.spk.build.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.morningtider.spk.build.dto.BuildInfoParameterDto;
import com.morningtider.spk.build.entity.BuildInfoParameterDo;
import com.morningtider.spk.build.mapper.BuildInfoParameterMapper;
import com.morningtider.spk.build.service.BuildInfoParameterService;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 从平台数据库读取组包参数字典。
 */
@Service
public class BuildInfoParameterServiceImpl
    extends ServiceImpl<BuildInfoParameterMapper, BuildInfoParameterDo>
    implements BuildInfoParameterService
{

    /**
     * {@inheritDoc}
     */
    @Override
    public List<BuildInfoParameterDto> listParameters() {
        return getBaseMapper()
            .listInDisplayOrder()
            .stream()
            .map(BuildInfoParameterDto::from)
            .toList();
    }
}
