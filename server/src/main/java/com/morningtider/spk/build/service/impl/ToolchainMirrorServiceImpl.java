package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.entity.ToolchainMirrorDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.build.service.ToolchainMirrorService;
import com.morningtider.spk.build.vo.ToolchainMirrorVo.Remove;
import com.morningtider.spk.build.vo.ToolchainMirrorVo.Save;
import com.morningtider.spk.platform.component.DeploymentProxies;
import jakarta.annotation.Resource;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 单条条件写入同时检查修订和选用状态。保存只检查输入格式，网络检查在访问时进行。
 */
@Service
public class ToolchainMirrorServiceImpl implements ToolchainMirrorService {

    private static final Pattern DOMAIN = Pattern.compile("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.])+[a-z]{2,63}");
    private static final Set<String> LOCAL = Set.of("localhost",
        "local",
        "internal",
        "lan",
        "home",
        "arpa",
        "onion");

    @Resource
    private ToolchainOriginMapper mapper;

    @Resource
    private DeploymentProxies deployed;

    @Value("${SPK_TOOLCHAIN_DEFAULT_SOURCE:}")
    private String initial;

    @Override
    public void save(Save request, String actor) {
        String id = request.id();
        if (deployed.mirrors().containsKey(id) || initial.equals(id)) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_RESERVED);
        if (!request.url().startsWith("https://")) throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_ADDRESS);
        String host = domain(request.url().substring(8));
        if ("hub.docker.com".equals(host)) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_RESERVED);
        String cdn =
            request.cdn() == null || request.cdn().isBlank()
                ? null
                : domain(request.cdn());
        // 在 JavaScript 安全整数范围内生成独立版本，避免删除再创建后接受旧页面的提交。
        long revision = ThreadLocalRandom.current().nextLong(1, 1L << 53);
        ToolchainMirrorDo row = new ToolchainMirrorDo(id, host, cdn, revision);
        requireChanged(id,
            mapper.save(row,
                request.revision(),
                actor,
                System.currentTimeMillis()));
    }

    @Override
    public void remove(Remove request) {
        requireChanged(request.id(),
            mapper.remove(request.id(), request.revision()));
    }

    private void requireChanged(String id, int count) {
        if (count == 1) return;
        if (("@managed:" + id).equals(mapper.selected())) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_ACTIVE);
        if (deployed.mirrors().containsKey(id)) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_RESERVED);
        throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_CONFLICT);
    }

    private static String domain(String host) {
        if (host.length() > 253 ||
            !DOMAIN.matcher(host).matches() ||
            LOCAL.contains(host.substring(host.lastIndexOf('.') + 1))) throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_ADDRESS);
        return host;
    }
}
