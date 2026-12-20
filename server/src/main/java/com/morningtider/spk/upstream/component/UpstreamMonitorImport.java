package com.morningtider.spk.upstream.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamMonitorDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import jakarta.validation.Validator;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 部署时可在程序包旁显式附带一次性公开版本检测清单。
 * 只新增检测项目，已有仓库由工作台管理，不重置用户编辑的配置。
 */
@Component
@Slf4j
public class UpstreamMonitorImport {

    @Resource
    private UpstreamWorkflowService workflows;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private Validator validator;

    /**
     * 仅加载已部署 JAR 目录中的清单，不读取工作区或上传目录的文件。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        File jar = new ApplicationHome(UpstreamMonitorImport.class).getSource();
        if (jar == null || !jar.isFile()) return;
        Path plan = jar.toPath().resolveSibling("initial-monitors.json");
        if (!Files.isRegularFile(plan, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            importOnce(plan);
        } catch (IOException | RuntimeException failure) {
            log.error("无法导入版本检测清单，异常类型 {}",
                failure.getClass().getSimpleName());
        }
    }

    void importOnce(Path plan) throws IOException {
        if (Files.size(plan) > 65536) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        UpstreamMonitorDto[] requests = mapper.readValue(plan.toFile(),
            UpstreamMonitorDto[].class);
        if (requests == null || requests.length > 50) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        for (UpstreamMonitorDto request : requests) {
            if (request == null || !validator.validate(request).isEmpty()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
            }
        }

        List<String> created = new ArrayList<>();
        for (UpstreamMonitorDto request : requests) {
            try {
                UpstreamProjectDto project = workflows.monitor(request,
                    "system:deployment");
                created.add(project.id());
            } catch (UpstreamException e) {
                if (!UpstreamErrorCode.MONITOR_EXISTS.getCode().equals(e.getErrorCode())) throw e;
            }
        }
        Files.move(plan,
            plan.resolveSibling("initial-monitors.applied.json"),
            StandardCopyOption.REPLACE_EXISTING);
        log.info("导入版本检测清单，本次新建 {} 项，跳过 {} 项",
            created.size(),
            requests.length - created.size());
        for (String id : created) {
            try {
                projects.check(id);
            } catch (RuntimeException e) {
                log.warn("项目 {} 的首次检测失败，保留定时检测，异常类型 {}",
                    id,
                    e.getClass().getSimpleName());
            }
        }
    }
}
