package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.platform.dto.PlatformEventDto;
import com.morningtider.spk.platform.mapper.PlatformEventMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 管理统一事件记录。
 */
@Service
public class PlatformEventServiceImpl implements PlatformEventService {

    @Resource
    private PlatformEventMapper events;

    @Override
    public void record(String category,
        String id,
        String outcome,
        String errorCode) {
        events.insert(new PlatformEventDto(UUID.randomUUID().toString(),
                category,
                id,
                outcome,
                errorCode,
                Instant.now().toEpochMilli()));
    }

    @Override
    public List<PlatformEventDto> recent(String category) {
        return events.recent(category);
    }
}
