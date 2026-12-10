package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.dto.GitFetchSettings;
import org.apache.ibatis.annotations.Mapper;

/** 持久化全平台的源码拉取策略。 */
@Mapper
public interface GitFetchSettingsMapper {
    /** 读取当前配置。 */
    GitFetchSettings current();

    /** 原子替换单行平台配置。 */
    void update(GitFetchSettings settings);
}
