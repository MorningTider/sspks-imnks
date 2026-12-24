package com.morningtider.spk.common.component;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Path;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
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
     * 使用文件摘要作为 ETag。续传校验值不匹配时发送完整文件。
     *
     * @param file 下载文件的路径
     * @param filename 浏览器显示的附件文件名
     * @param sha256 文件的 SHA-256 摘要
     * @param request 当前文件请求
     * @return 带附件响应头和 ETag 的文件响应
     * @throws IOException 无法读取文件长度
     */
    public ResponseEntity<Resource> create(Path file,
        String filename,
        String sha256,
        HttpServletRequest request) throws IOException {
        String ifRange =
            request.getHeader(HttpHeaders.RANGE) == null
                ? null
                : request.getHeader(HttpHeaders.IF_RANGE);
        return build(file, filename, sha256, ifRange);
    }

    /**
     * 获取完整下载响应，供离线恢复演练验证目录对应的文件流。
     *
     * @param file 下载文件的路径
     * @param filename 附件文件名
     * @param sha256 文件摘要
     * @return 无范围请求时返回的完整附件
     * @throws IOException 无法读取文件时抛出
     */
    public ResponseEntity<Resource> create(Path file,
        String filename,
        String sha256) throws IOException {
        return build(file, filename, sha256, null);
    }

    private ResponseEntity<Resource> build(Path file,
        String filename,
        String sha256,
        String ifRange) throws IOException {
        String etag = "\"" + sha256 + "\"";
        FileSystemResource resource = new FileSystemResource(file);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment()
                    .filename(filename)
                    .build()
                    .toString())
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .eTag(etag);
        if (ifRange != null && !etag.equals(ifRange.strip())) {
            // 使用完整文件流，避免 MVC 再按本次 Range 请求截取文件。
            return response
                .contentLength(resource.contentLength())
                .body(new InputStreamResource(resource::getInputStream));
        }
        return response.body(resource);
    }
}
