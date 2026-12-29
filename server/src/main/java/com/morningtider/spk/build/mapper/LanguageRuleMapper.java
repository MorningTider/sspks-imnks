package com.morningtider.spk.build.mapper;

import org.apache.ibatis.annotations.Mapper;

/** 保存完整语言策略，不允许旧页面覆盖更新。 */
@Mapper
public interface LanguageRuleMapper {
    /** 已保存规则及操作人。 */
    record Row(long revision, String rulesJson, String actor, long createdAt) {}

    /** 读取生效修订。 */
    Row current();
    /**
     * 按修订号追加。
     *
     * @param row 下一修订
     * @return 写入数量
     */
    int append(Row row);
}
