package com.morningtider.spk.artifact.component;

import com.morningtider.spk.artifact.service.SpkDownloadService;
import jakarta.annotation.Resource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 在 SPK 文件成功写入 HTTP 响应后记录完整下载和从零开始的分段下载。
 */
@Slf4j
@Component
public class SpkDownloadStatisticsFilter extends OncePerRequestFilter {

    public static final String ARTIFACT_ID_ATTRIBUTE =
        SpkDownloadStatisticsFilter.class.getName() + ".artifactId";

    @Resource
    private SpkDownloadService spkDownloadService;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equals(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
        HttpServletResponse response,
        FilterChain chain) throws IOException, ServletException {
        chain.doFilter(request, response);
        Object artifactId = request.getAttribute(ARTIFACT_ID_ATTRIBUTE);
        if (!(artifactId instanceof String id)) {
            return;
        }

        String contentRange = response.getHeader(HttpHeaders.CONTENT_RANGE);
        boolean initialRange =
            response.getStatus() == HttpServletResponse.SC_PARTIAL_CONTENT &&
            contentRange != null &&
            contentRange.startsWith("bytes 0-");
        if (response.getStatus() == HttpServletResponse.SC_OK || initialRange) {
            try {
                spkDownloadService.recordDownload(id);
            } catch (DataAccessException exception) {
                log.warn("无法记录安装包下载次数，安装包标识 {}", id);
            }
        }
    }
}
