package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.entity.BuildInfoParameterDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/**
 * 查询 INFO 参数字典。
 */
@Mapper
public interface BuildInfoParameterMapper
    extends BaseMapper<BuildInfoParameterDo>
{
    /**
     * 按展示顺序读取参数，同序号按字段名排序。
     *
     * @return 排序后的字典记录
     */
    public List<BuildInfoParameterDo> listInDisplayOrder();
}
