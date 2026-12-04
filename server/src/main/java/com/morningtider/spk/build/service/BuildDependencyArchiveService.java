package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Settings;
import java.io.InputStream;

/**
 * 管理供离线构建使用的依赖归档。
 */
public interface BuildDependencyArchiveService {
    /**
     * 读取归档导入状态及最近导入的内容。
     *
     * @return 可用状态、上传限制及归档列表
     */
    public Settings list();

    /**
     * 校验归档并保存到其内容摘要对应的位置。
     *
     * @param content 上传流
     * @param size 压缩文件字节数
     * @param expectedSha256 可选的预期摘要
     * @return 已保存的归档
     */
    public BuildDependencyArchiveDto upload(InputStream content,
        long size,
        String expectedSha256);
    /**
     * 读取镜像归档，并通过预期摘要校验后保存。
     *
     * @param url 受信镜像归档 URL
     * @param expectedSha256 必填的预期摘要
     * @return 已保存的归档
     */
    public BuildDependencyArchiveDto fetch(String url, String expectedSha256);
}
