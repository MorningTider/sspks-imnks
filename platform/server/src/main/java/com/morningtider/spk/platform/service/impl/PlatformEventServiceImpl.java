package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.platform.dto.PlatformEventDto;
import com.morningtider.spk.platform.dto.PlatformEventReadDto;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.mapper.PlatformEventMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理统一事件记录。
 */
@Service
public class PlatformEventServiceImpl implements PlatformEventService {

    @Resource
    private PlatformEventMapper events;

    @Resource
    private PlatformWebhookService webhook;

    @Override
    @Transactional
    public void record(String category,
        String id,
        String outcome,
        String errorCode) {
        String eventId = UUID.randomUUID().toString();
        long now = Instant.now().toEpochMilli();
        events.insert(new PlatformEventDto(eventId,
                category,
                id,
                outcome,
                errorCode,
                now,
                false));
        webhook.enqueue(new PlatformWebhookEventDto(eventId,
                category,
                id,
                outcome,
                errorCode,
                now));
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
