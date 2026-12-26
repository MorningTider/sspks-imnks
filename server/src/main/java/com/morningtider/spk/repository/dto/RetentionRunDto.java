package com.morningtider.spk.repository.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 管理员确认的保留策略和完整预览清单。截断的预览不能用于立即清理。
 */
public record RetentionRunDto(@NotNull @Valid RetentionPolicyDto policy,
    @NotNull
    @Size(min = 1, max = 100)
    List<@NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,36}") String> artifactIds) {}
