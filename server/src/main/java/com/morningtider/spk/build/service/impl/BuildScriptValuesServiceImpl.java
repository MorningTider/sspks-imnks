package com.morningtider.spk.build.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildScriptValuesMapper;
import com.morningtider.spk.build.service.BuildScriptValuesService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 校验尺寸和输出声明，将结果与任务状态一同保存。
 */
@Service
public class BuildScriptValuesServiceImpl implements BuildScriptValuesService {

    private static final int MAX_BYTES = 64 * 1024;

    @Resource
    private ObjectMapper json;

    @Resource
    private BuildScriptValuesMapper mapper;

    @Override
    public void configure(String taskId, BuildScriptValuesDto values) {
        if (values != null) {
            // 同一任务的输入来自多个上游节点时仍执行总大小限制。
            if (write(values.inputs()).getBytes(StandardCharsets.UTF_8).length >
                MAX_BYTES) {
                throw invalid();
            }
            mapper.configure(taskId, write(values));
        }
    }

    @Override
    public BuildScriptValuesDto configuration(String taskId) {
        String snapshot = mapper.specification(taskId);
        try {
            return snapshot == null
                ? null
                : json.readValue(snapshot, BuildScriptValuesDto.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid saved script values",
                failure);
        }
    }

    @Override
    public String prepare(String taskId,
        boolean succeeded,
        MultipartFile values) throws IOException {
        BuildScriptValuesDto spec = configuration(taskId);
        boolean expected =
            succeeded && spec != null && !spec.outputs().isEmpty();
        if (expected != (values != null) ||
            (values != null && values.getSize() > MAX_BYTES)) {
            throw invalid();
        }
        if (values == null) {
            return null;
        }
        try (InputStream stream = values.getInputStream()) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw invalid();
            }
            JsonNode object = json
                .reader()
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(bytes);
            if (object == null ||
                !object.isObject() ||
                object.size() != spec.outputs().size() ||
                spec
                    .outputs()
                    .stream()
                    .anyMatch(port -> !port.type().accepts(object.get(port.name())))) {
                throw invalid();
            }
            return write(object);
        } catch (JsonProcessingException failure) {
            throw invalid();
        }
    }

    @Override
    public void saveOutputs(String taskId, String outputs) {
        if (outputs != null) {
            mapper.saveOutputs(taskId, outputs);
        }
    }

    @Override
    public JsonNode outputs(String taskId) {
        String snapshot = mapper.outputs(taskId);
        try {
            return snapshot == null
                ? json.createObjectNode()
                : json.readTree(snapshot);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid saved script outputs",
                failure);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot serialize script values",
                failure);
        }
    }

    private BuildException invalid() {
        return new BuildException(BuildErrorCode.BUILD_SCRIPT_VALUES_INVALID);
    }
}
