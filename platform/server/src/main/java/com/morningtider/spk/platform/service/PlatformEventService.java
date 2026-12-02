package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.PlatformEventDto;
import java.util.List;

/**
 * 记录并查询平台事件。
 */
public interface PlatformEventService {
    /**
     * 记录已保存对象的检测结果。
     *
     * @param category 对象类别
     * @param id 对象标识
     * @param outcome 检测结果
     * @param errorCode 公开业务错误码
     */
    void record(String category, String id, String outcome, String errorCode);

    /**
     * 返回最近事件。
     *
     * @param category 分类，可为空
     * @return 事件摘要
     */
    List<PlatformEventDto> recent(String category);
}
