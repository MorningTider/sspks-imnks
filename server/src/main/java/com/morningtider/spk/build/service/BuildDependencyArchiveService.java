package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.EntryDigest;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Settings;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/**
 * 管理供离线构建使用的依赖归档。
 */
public interface BuildDependencyArchiveService {
    /**
     * 按普通应用归档规则校验试构建内容，校验后删除暂存文件。
     *
     * @param content 应用归档
     * @param size 归档长度
     * @return 内容摘要
     */
    String verifyApplication(InputStream content, long size);

    /**
     * 读取归档导入状态及最近导入的内容。
     *
     * @return 可用状态、上传限制及归档列表
     */
    public Settings list();

    /**
     * 在近期归档中查找依次包含指定文件的归档，复核条目与归档摘要。
     *
     * @param settings 已读取的归档状态及候选归档
     * @param entries 预期条目，按归档内顺序排列
     * @return 条目全部匹配且归档摘要一致的归档
     */
    public Optional<BuildDependencyArchiveDto> findMatching(Settings settings,
        List<EntryDigest> entries);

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
     * 保存供独立打包节点使用的应用归档。
     *
     * @param content 已完成构建的 gzip tar 流
     * @param size 压缩文件字节数
     * @return 已保存的归档
     */
    public BuildDependencyArchiveDto uploadApplication(InputStream content,
        long size);

    /** 校验本地应用归档的预期摘要，再按应用归档规则存储。 */
    BuildDependencyArchiveDto uploadApplication(InputStream content,
        long size,
        String expectedSha256);
    /**
     * 读取已保存归档的摘要和大小。
     *
     * @param sha256 已确认的归档摘要
     * @return 归档信息
     */
    BuildDependencyArchiveDto describe(String sha256);

    /**
     * 读取镜像归档，并通过预期摘要校验后保存。
     *
     * @param url 受信镜像归档 URL
     * @param expectedSha256 必填的预期摘要
     * @return 已保存的归档
     */
    public BuildDependencyArchiveDto fetch(String url, String expectedSha256);

    /** 固定镜像中的原文件，并保存为包含单个文件的构建归档。 */
    public BuildDependencyArchiveDto fetchBinary(String url,
        String expectedSha256,
        String name);
}
