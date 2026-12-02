package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.entity.UpstreamScheduleDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.UpstreamScheduleMapper;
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

    @Override
    public int interval(String id) {
        requireProject(id);
        UpstreamScheduleDo schedule = upstreamScheduleMapper.selectById(id);
        return schedule == null ? 0 : schedule.getIntervalMinutes();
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
        return (upstreamScheduleMapper.claim(id, now) == 1 ||
            upstreamScheduleMapper.selectById(id) == null);
    }

    private void requireProject(String id) {
        if (upstreamProjectMapper.selectById(id) == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND);
        }
    }
}
