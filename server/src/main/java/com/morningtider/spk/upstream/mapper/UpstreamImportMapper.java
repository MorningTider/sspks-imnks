package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamImportDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 保存上游附件导入的来源记录。
 */
@Mapper
public interface UpstreamImportMapper extends BaseMapper<UpstreamImportDo> {}
