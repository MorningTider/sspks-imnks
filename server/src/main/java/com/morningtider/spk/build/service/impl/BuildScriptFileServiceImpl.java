package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.dto.BuildScriptFilesDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildScriptFileMapper;
import com.morningtider.spk.build.service.BuildScriptFileService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 以有界的普通文件作为节点输出，与任务状态一起持久化。
 */
@Service
public class BuildScriptFileServiceImpl implements BuildScriptFileService {

    private static final int MAX_BYTES = 8 * 1024 * 1024;

    @Resource
    private BuildScriptFileMapper mapper;

    @Override
    public void configure(String taskId, boolean output, List<Source> inputs) {
        if (!output && inputs.isEmpty()) {
            return;
        }
        mapper.configure(taskId, output);
        if (!inputs.isEmpty()) {
            mapper.saveInputs(taskId, inputs);
        }
    }

    @Override
    public BuildScriptFilesDto configuration(String taskId) {
        Boolean output = mapper.outputRequired(taskId);
        return output == null
            ? null
            : new BuildScriptFilesDto(output, mapper.inputNames(taskId));
    }

    @Override
    public Content prepare(String taskId,
        boolean succeeded,
        MultipartFile file) throws IOException {
        boolean expected =
            succeeded && Boolean.TRUE.equals(mapper.outputRequired(taskId));
        if (expected != (file != null) ||
            (file != null && file.getSize() > MAX_BYTES)) {
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_FILE_INVALID);
        }
        if (file == null) {
            return null;
        }
        try (InputStream stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new BuildException(BuildErrorCode.BUILD_SCRIPT_FILE_INVALID);
            }
            return new Content(bytes, sha256(bytes));
        }
    }

    @Override
    public void saveOutput(String taskId, Content output) {
        if (output != null) {
            mapper.saveOutput(taskId, output);
        }
    }

    @Override
    public Content output(String taskId) {
        return require(mapper.output(taskId));
    }

    @Override
    public Content input(String taskId, String leaseId, String name) {
        return require(mapper.input(taskId, leaseId, name, System.currentTimeMillis()));
    }

    private Content require(Content content) {
        if (content == null) {
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_FILE_NOT_FOUND);
        }
        return content;
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
