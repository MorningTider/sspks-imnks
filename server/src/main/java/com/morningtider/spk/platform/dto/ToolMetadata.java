package com.morningtider.spk.platform.dto;

import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import java.net.Proxy;
import java.util.List;

/** 平台读取版本或摘要的协议。与 Worker 下载归档的授权相互独立。 */
public enum ToolMetadata {
    NPM("npm",
        "Node 包管理器",
        "registry.npmjs.org",
        List.of("npm", "pnpm", "yarn")),
    PYPI("pypi", "CMake 版本和摘要", "pypi.org", List.of("cmake")),
    PACKAGIST("packagist",
        "Composer 版本",
        "repo.packagist.org",
        List.of("composer")),
    COMPOSER("composer",
        "Composer 摘要",
        "getcomposer.org",
        List.of("composer"));

    private final Ecosystem ecosystem;
    private final List<String> templates;

    ToolMetadata(String id, String label, String host, List<String> templates) {
        this.ecosystem = new Ecosystem("tool-" + id,
            "平台查询 · " + label,
            host,
            "");
        this.templates = templates;
    }

    /** 返回管理页选项。 */
    public Ecosystem ecosystem() {
        return ecosystem;
    }

    /** 按构建模板区分需要访问的版本服务。 */
    public boolean supports(String template) {
        return templates.contains(template);
    }

    /** 生成协议内的规范请求地址。 */
    public String url(String path) {
        return "https://" + ecosystem.origin() + path;
    }

    /** 平台内部使用的已授权出口，不序列化到响应或 Worker 租约。 */
    public record Endpoint(String origin,
        String base,
        String route,
        Proxy proxy) {}
}
