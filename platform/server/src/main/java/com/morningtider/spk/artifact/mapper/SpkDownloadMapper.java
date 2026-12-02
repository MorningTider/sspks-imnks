package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkDownloadDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 安装包下载统计的持久化接口。
 */
@Mapper
public interface SpkDownloadMapper extends BaseMapper<SpkDownloadDo> {
    /**
     * 统计某个安装包已记录的下载请求。
     *
     * @param artifactId 安装包标识
     * @return 下载请求次数
     */
    long countDownloads(@Param("artifactId") String artifactId);
}
