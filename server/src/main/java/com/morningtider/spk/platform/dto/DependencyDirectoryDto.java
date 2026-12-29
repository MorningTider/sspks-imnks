package com.morningtider.spk.platform.dto;

import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import java.util.List;

/**
 * 管理员可选依赖源、当前优先级和部署授权变动提示。
 */
public record DependencyDirectoryDto(long revision,
    String catalog,
    List<Group> groups,
    List<Ecosystem> ecosystems,
    List<Repository> repositories,
    List<String> proxies,
    boolean requiresReview) {}
