package com.morningtider.spk.build.support;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.springframework.web.multipart.MultipartFile;

/**
 * 将本地执行产物交给平台已有的流式入库逻辑。
 */
public record LocalBuildFile(Path path, long size) implements MultipartFile {
    @Override
    public String getName() {
        return path.getFileName().toString();
    }

    @Override
    public String getOriginalFilename() {
        return getName();
    }

    @Override
    public String getContentType() {
        return "application/octet-stream";
    }

    @Override
    public boolean isEmpty() {
        return size == 0;
    }

    @Override
    public long getSize() {
        return size;
    }

    @Override
    public byte[] getBytes() throws IOException {
        return Files.readAllBytes(path);
    }

    @Override
    public InputStream getInputStream() throws IOException {
        return Files.newInputStream(path);
    }

    @Override
    public void transferTo(File destination) throws IOException {
        transferTo(destination.toPath());
    }

    @Override
    public void transferTo(Path destination) throws IOException {
        Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
    }
}
