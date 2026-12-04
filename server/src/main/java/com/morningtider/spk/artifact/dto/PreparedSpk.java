package com.morningtider.spk.artifact.dto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 已完成文件检查的暂存包，调用方使用后关闭。
 */
public record PreparedSpk(Path file,
    Map<String, String> info,
    byte[] infoContent,
    String sha256,
    long size) implements AutoCloseable {
    @Override
    public void close() throws IOException {
        Files.deleteIfExists(file);
    }
}
