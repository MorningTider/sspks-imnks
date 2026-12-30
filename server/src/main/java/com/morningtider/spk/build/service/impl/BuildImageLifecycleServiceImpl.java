package com.morningtider.spk.build.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.dto.DockerInventoryDto;
import com.morningtider.spk.build.dto.DockerInventoryDto.Receipt;
import com.morningtider.spk.build.entity.WorkerPoolDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper.Action;
import com.morningtider.spk.build.mapper.WorkerPoolMapper;
import com.morningtider.spk.build.service.BuildImageLifecycleService;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Command;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Reply;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Request;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 服务器不访问 Docker 套接字。管理员单项授权，执行池再次领取并核对真实镜像。 */
@Service
public class BuildImageLifecycleServiceImpl
    implements BuildImageLifecycleService
{

    @Resource
    private BuildImageLifecycleMapper mapper;

    @Resource
    private BuildAdmission admission;

    @Resource
    private WorkerPoolMapper pools;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private ObjectMapper json;

    // 重启后必须重新取得主机实测值，历史采样不能替代在场证明。
    private final Map<String, DockerInventoryDto> inventoryByHost =
        new ConcurrentHashMap<>();

    private ImageLifetimeSnapshot snapshot(long now, String checking) {
        return new ImageLifetimeSnapshot(now,
            checking,
            mapper,
            projects.selectList(Wrappers.lambdaQuery(UpstreamProjectDo.class).select(UpstreamProjectDo::getId,
                    UpstreamProjectDo::getName)),
            settings.automation().environments(),
            pools.all(),
            Map.copyOf(inventoryByHost));
    }

    @Override
    @Transactional(readOnly = true)
    public BuildImageLifecycleVo overview() {
        return snapshot(System.currentTimeMillis(), null).view();
    }

    @Override
    @Transactional
    public Reply reclaim(Request request, String actor) {
        if (request == null ||
            !DockerInventoryDto.imageId(request.image()) ||
            !request.image().equals(request.actualImageId())) throw blocked();
        admission.lockQueue();
        long now = System.currentTimeMillis();
        mapper.expire(now - ImageLifetimeSnapshot.RESULT_WINDOW);
        WorkerPoolDo owner = snapshot(now, null).eligibleOwner(request.image(),
            request.preparedAt());
        if (owner == null) throw blocked();
        mapper.queue(new Action(UUID.randomUUID().toString(),
                owner.getPool(),
                owner.getHostId(),
                request.image(),
                request.preparedAt(),
                "QUEUED",
                now),
            actor);
        return new Reply("QUEUED",
            "已提交单个试构建镜像的回收申请，等待主机复核。");
    }

    private BuildException blocked() {
        return new BuildException(BuildErrorCode.BUILD_IMAGE_RECLAIM_BLOCKED);
    }

    @Override
    @Transactional
    public Command report(String pool,
        String host,
        String inventory,
        String result) {
        if (inventory == null && result == null) return null;
        admission.lockQueue();
        WorkerPoolDo owner = pools.find(pool);
        if (owner == null || !owner.getHostId().equals(host)) return null;
        long now = System.currentTimeMillis();
        if (result != null) {
            mapper.expire(now - ImageLifetimeSnapshot.RESULT_WINDOW);
            Receipt receipt = parse(result, Receipt.class, 512);
            if (receipt != null &&
                receipt.state() != null &&
                Set.of("SUCCEEDED", "FAILED", "BLOCKED").contains(receipt.state())) {
                mapper.transition(pool,
                    host,
                    receipt.id(),
                    receipt.imageId(),
                    "DISPATCHED",
                    receipt.state(),
                    now);
            }
        }
        DockerInventoryDto sample = parseInventory(inventory);
        if (sample == null || !sample.valid(now)) {
            inventoryByHost.remove(host);
            return null;
        }
        DockerInventoryDto old = inventoryByHost.get(host);
        if (old != null && sample.sampledAt() < old.sampledAt()) return null;
        inventoryByHost.put(host, sample);
        Action action = mapper.pending(pool, host);
        if (action == null) return null;
        if (action.updatedAt() < now - ImageLifetimeSnapshot.RESULT_WINDOW) {
            mapper.expire(now - ImageLifetimeSnapshot.RESULT_WINDOW);
            return null;
        }
        WorkerPoolDo confirmed = snapshot(now, action.id()).eligibleOwner(action.imageId(),
            action.lastUsedAt());
        boolean authorized =
            confirmed != null &&
            confirmed.getPool().equals(pool) &&
            confirmed.getHostId().equals(host);
        long issued = System.currentTimeMillis();
        int changed = mapper.transition(pool,
            host,
            action.id(),
            action.imageId(),
            "QUEUED",
            authorized ? "DISPATCHED" : "BLOCKED",
            issued);
        if (!authorized || changed != 1) return null;
        return new Command(action.id(),
            action.imageId(),
            action.imageId(),
            action.lastUsedAt(),
            issued + 10000);
    }

    private DockerInventoryDto parseInventory(String text) {
        if (text == null || !text.startsWith("gzip:")) return parse(text,
            DockerInventoryDto.class,
            262144);
        // 大型清单必须完整解压后一次性替换旧快照，不能让分批查询的中间结果授权回收。
        if (text.length() > 1024 * 1024) return null;
        int limit = 8 * 1024 * 1024;
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(text.substring(5))))) {
            byte[] bytes = input.readNBytes(limit + 1);
            return bytes.length > limit
                ? null
                : json.readValue(bytes, DockerInventoryDto.class);
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private <T> T parse(String text, Class<T> type, int limit) {
        if (text == null || text.length() > limit) return null;
        try {
            return json.readValue(text, type);
        } catch (JsonProcessingException invalidSample) {
            // 可选的 Docker 观察失败不干扰池进程对齐。
            return null;
        }
    }
}
