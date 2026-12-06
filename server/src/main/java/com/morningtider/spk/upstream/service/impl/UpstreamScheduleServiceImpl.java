package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.entity.UpstreamScheduleDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.UpstreamScheduleMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleMapper;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

/**
 * 保存项目检测间隔，使用到期条件更新防止重复领取。
 */
@Service
public class UpstreamScheduleServiceImpl implements UpstreamScheduleService {

    @Resource
    private UpstreamProjectMapper upstreamProjectMapper;

    @Resource
    private UpstreamScheduleMapper upstreamScheduleMapper;

    @Resource
    private UpstreamWorkflowScheduleMapper calendars;

    @Override
    public Schedule schedule(String id) {
        requireProject(id);
        UpstreamScheduleDo schedule = upstreamScheduleMapper.selectById(id);
        return schedule == null
            ? new Schedule(0, null)
            : new Schedule(schedule.getIntervalMinutes(),
                  schedule.getNextCheckAt() == 0
                      ? null
                      : schedule.getNextCheckAt());
    }

    @Override
    public int setInterval(String id, int minutes) {
        requireProject(id);
        if (minutes < 0 || minutes > 10080) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INTERVAL_INVALID);
        }
        if (minutes == 0) {
            upstreamScheduleMapper.deleteById(id);
        } else {
            upstreamScheduleMapper.saveInterval(id, minutes);
        }
        return minutes;
    }

    @Override
    public boolean claim(String id, long now) {
        return (calendars.selectById(id) == null &&
            (upstreamScheduleMapper.claim(id, now) == 1 ||
                upstreamScheduleMapper.selectById(id) == null));
    }

    private void requireProject(String id) {
        if (upstreamProjectMapper.selectById(id) == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND);
        }
    }
}
