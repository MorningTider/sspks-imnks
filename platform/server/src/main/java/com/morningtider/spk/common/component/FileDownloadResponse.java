package com.morningtider.spk.common.component;

import java.nio.file.Path;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/**
 * 统一生成文件下载响应。
 */
@Component
public class FileDownloadResponse {

    /**
     * 使用文件摘要作为 ETag，并设置附件下载名称。
     *
     * @param file 下载文件的路径
     * @param filename 浏览器显示的附件文件名
     * @param sha256 文件的 SHA-256 摘要
     * @return 带附件响应头和 ETag 的文件响应
     */
    // prettier-ignore
    public ResponseEntity<FileSystemResource> create(Path file
            , String filename
            , String sha256) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(
            ContentDisposition.attachment().filename(filename).build()
        );
        return ResponseEntity.ok()
            .headers(headers)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .eTag(sha256)
            .body(new FileSystemResource(file));
    }
}
