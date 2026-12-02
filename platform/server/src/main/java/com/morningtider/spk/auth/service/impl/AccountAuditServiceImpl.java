package com.morningtider.spk.auth.service.impl;

import com.morningtider.spk.auth.dto.AccountAuditDto;
import com.morningtider.spk.auth.entity.AccountAuditAction;
import com.morningtider.spk.auth.entity.AccountAuditDo;
import com.morningtider.spk.auth.mapper.AccountAuditMapper;
import com.morningtider.spk.auth.service.AccountAuditService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 保存和查询平台数据库中的账号审计记录。
 */
@Service
public class AccountAuditServiceImpl implements AccountAuditService {

    @Resource
    private AccountAuditMapper accountAuditMapper;

    @Override
    public void record(String username, AccountAuditAction action) {
        AccountAuditDo event = new AccountAuditDo();
        event.setId(UUID.randomUUID().toString());
        event.setUsername(username);
        event.setAction(action.name());
        event.setOccurredAt(Instant.now().toEpochMilli());
        accountAuditMapper.insert(event);
    }

    @Override
    public List<AccountAuditDto> listRecent() {
        return accountAuditMapper
            .listRecent()
            .stream()
            .map(event ->
                new AccountAuditDto(event.getId(),
                    event.getUsername(),
                    event.getAction(),
                    event.getOccurredAt()))
            .toList();
    }
}
