package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.platform.dto.PlatformEventDto;
import com.morningtider.spk.platform.dto.PlatformEventReadDto;
import com.morningtider.spk.platform.mapper.PlatformEventMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
                Instant.now().toEpochMilli(),
                false));
    }

    @Override
    public List<PlatformEventDto> recent(String category, String username) {
        return events.recent(category, username);
    }

    @Override
    public void markRead(String category,
        String username,
        List<PlatformEventReadDto> displayed) {
        Set<PlatformEventReadDto> selected = new HashSet<>(displayed);
        List<PlatformEventDto> unread = events
            .recent(category, username)
            .stream()
            .filter(event ->
                    !event.read() &&
                    selected.contains(new PlatformEventReadDto(event.id(), event.category())))
            .toList();
        if (!unread.isEmpty()) {
            events.markRead(username, unread);
        }
    }
}
