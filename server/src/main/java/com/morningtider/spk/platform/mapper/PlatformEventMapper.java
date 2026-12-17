package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.dto.PlatformEventDto;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 写入检测历史并统一查询现有操作记录。
 */
@Mapper
public interface PlatformEventMapper {
    /** 读取当前尚未恢复的告警，跨进程重启去重。 */
    List<String> activeWarnings();

    /**
     * 写入一次检测结果。
     *
     * @param event 事件摘要
     */
    void insert(@Param("event") PlatformEventDto event);

    /**
     * 按事件发生时间倒序读取最近记录。
     *
     * @param category 分类，可为空
     * @param username 当前管理员
     * @return 最近 100 条记录
     */
    List<PlatformEventDto> recent(@Param("category") String category,
        @Param("username") String username);

    /**
     * 将页面展示的事件记为已读。
     *
     * @param username 当前管理员
     * @param events 要标记的近期事件
     */
    void markRead(@Param("username") String username,
        @Param("events") List<PlatformEventDto> events);
}
