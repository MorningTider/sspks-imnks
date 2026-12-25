package com.morningtider.spk.acceptance.component;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.acceptance.dto.AcceptanceTaskDto;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 对验收策略严格解码，保存脱敏证据并检查每一次状态迁移的修订号。
 */
@Component
public class AcceptanceRecords {

    private static final ObjectMapper JSON = JsonMapper.builder()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .build();

    @Resource
    private AcceptanceTaskMapper tasks;

    /**
     * 解析运行快照，禁止额外字段和重复键。
     *
     * @param content 策略 JSON
     * @return 固定的策略
     */
    public AcceptancePolicy policy(String content) {
        if (content == null || content.length() > 16384) throw new AcceptanceException(AcceptanceErrorCode.POLICY);
        try {
            JsonNode tree = JSON.readTree(content);
            for (String flag : List.of("restart", "checkMenu", "checkBackup")) {
                if (tree.has(flag) && !tree.get(flag).isBoolean()) throw new AcceptanceException(AcceptanceErrorCode.POLICY);
            }
            AcceptancePolicy input = JSON.treeToValue(tree,
                AcceptancePolicy.class);
            if (input == null) throw new AcceptanceException(AcceptanceErrorCode.POLICY);
            AcceptancePolicy result = new AcceptancePolicy(input.deviceId(),
                input.groupName(),
                input.mode(),
                input.baseline(),
                input.timeoutSeconds(),
                input.restart(),
                input.healthPort(),
                input.healthPath(),
                input.dataPaths() == null ? List.of() : input.dataPaths(),
                input.checkMenu(),
                input.checkBackup());
            if (!result.valid()) throw new AcceptanceException(AcceptanceErrorCode.POLICY);
            return result;
        } catch (JsonProcessingException invalid) {
            throw new AcceptanceException(AcceptanceErrorCode.POLICY, invalid);
        }
    }

    /**
     * 序列化快照及证据。
     *
     * @param value 受控字段
     * @return 保存文本
     */
    public String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new AcceptanceException(AcceptanceErrorCode.STORAGE, failure);
        }
    }

    /**
     * 读取一次验收的全部观察值。
     *
     * @param task 验收记录
     * @return 检查项
     */
    public List<Check> checks(AcceptanceTaskDo task) {
        try {
            return JSON.readValue(task.getChecksJson(),
                new TypeReference<List<Check>>() {});
        } catch (JsonProcessingException failure) {
            throw new AcceptanceException(AcceptanceErrorCode.STORAGE, failure);
        }
    }

    /**
     * 转换工作台记录，只返回明确允许的字段。
     *
     * @param task 设备任务
     * @return 脱敏信息
     */
    public AcceptanceTaskDto describe(AcceptanceTaskDo task) {
        return new AcceptanceTaskDto(task.getId(),
            task.getProjectId(),
            task.getRunId(),
            task.getNodeId(),
            task.getArtifactId(),
            task.getPackageId(),
            task.getVersion(),
            task.getSha256(),
            task.getDeviceId(),
            task.getDeviceName(),
            task.getHost(),
            task.getModel(),
            task.getArchitecture(),
            task.getDsmVersion(),
            task.getInstalledVersion(),
            task.getState(),
            task.getMessage(),
            task.getActor(),
            task.getCreatedAt(),
            task.getAuthorizedAt(),
            task.getStartedAt(),
            task.getCompletedAt(),
            task.getDeadline(),
            task.getRevision(),
            policy(task.getPolicyJson()),
            checks(task));
    }

    /**
     * 按标识读取。
     *
     * @param id 任务编号
     * @return 已保存设备任务
     */
    public AcceptanceTaskDo get(String id) {
        AcceptanceTaskDo task = tasks.selectById(id);
        if (task == null) throw new AcceptanceException(AcceptanceErrorCode.MISSING);
        return task;
    }

    /**
     * 以旧修订为条件推进一次任务，保留记录身份。
     *
     * @param task 任务及最新证据
     * @param state 新状态
     * @param message 公开说明
     */
    public void advance(AcceptanceTaskDo task, String state, String message) {
        task.setState(state);
        task.setMessage(message);
        if (tasks.advance(task) != 1) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        task.setRevision(task.getRevision() + 1);
    }
}
