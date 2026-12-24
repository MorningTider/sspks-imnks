package com.morningtider.spk.upstream.component;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import org.springframework.stereotype.Component;

/**
 * 将校验过的远程成品交给统一的安装包存储。
 */
@Component
public class UpstreamWorkflowSpkSources {

    @Resource
    private PackageStore packages;

    @Resource
    private ExternalCatalogClient client;

    @Resource
    private ExternalSourceConfigService catalogs;

    /**
     * 从静态 HTML 中取得唯一符合后缀的 HTTPS 安装包链接。
     *
     * @param address 页面地址
     * @param suffix 安装包文件名或可唯一定位的后缀
     * @return 解析后的下载地址
     * @throws IOException HTML 读取失败
     */
    public String discover(String address, String suffix) throws IOException {
        return discover(address, suffix, null);
    }

    /** 解析静态链接或用已固定的发行版本替换网页中的版本占位符。 */
    public String discover(String address,
        String suffix,
        String version) throws IOException {
        URI page = sourceUri(address);
        if (version != null && !version.matches("[a-zA-Z0-9._+-]{1,64}")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        String expected = fillVersion(suffix, version).toLowerCase(Locale.ROOT);
        if (!expected.matches("[a-z0-9._+-]{0,176}[.]spk")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        String html = new String(client.fetchPage(page),
            StandardCharsets.UTF_8);
        Set<String> matches = new LinkedHashSet<>();
        new ParserDelegator().parse(new StringReader(html),
            new HTMLEditorKit.ParserCallback() {
                @Override
                public void handleStartTag(HTML.Tag tag,
                    MutableAttributeSet attributes,
                    int position) {
                    if (tag == HTML.Tag.A &&
                        attributes.getAttribute(HTML.Attribute.HREF) instanceof
                            String href) {
                        URI link;
                        try {
                            String target = fillVersion(href.strip(), version);
                            link = page.resolve(target).normalize();
                        } catch (IllegalArgumentException ignored) {
                            return;
                        }
                        if ("https".equalsIgnoreCase(link.getScheme()) &&
                            link.getHost() != null &&
                            link.getRawUserInfo() == null &&
                            link.getRawFragment() == null &&
                            link
                                .getPath()
                                .toLowerCase(Locale.ROOT)
                                .endsWith(expected)) {
                            matches.add(link.toASCIIString());
                        }
                    }
                }
            },
            true);
        if (matches.size() != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_LINK_SELECTION);
        }
        return matches.iterator().next();
    }

    private String fillVersion(String value, String version) {
        return version == null
            ? value
            : value
                  .replace("{version}", version)
                  .replace("%7Bversion%7D", version)
                  .replace("%7bversion%7d", version);
    }

    /**
     * 下载允许域内的 SPK，按期望 SHA-256 校验并保存草稿。
     *
     * @param address 文件地址
     * @param checksum 发行方声明或管理员事先核验的文件摘要
     * @return 已入库的套件版本
     * @throws Exception 下载或校验失败
     */
    public SpkArtifactDto fetch(String address,
        String checksum) throws Exception {
        return fetch(null, address, checksum);
    }

    /**
     * 将校验通过的远程文件与其实际运行绑定。
     *
     * @param runId 运行标识
     * @param address 来源地址
     * @param checksum 声明摘要
     * @return 入库制品
     * @throws Exception 下载或校验失败
     */
    public SpkArtifactDto fetch(String runId,
        String address,
        String checksum) throws Exception {
        URI uri = sourceUri(address);
        if (!checksum.matches("[A-Fa-f0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        Path temp = Files.createTempFile("workflow-spk-", ".tmp");
        try {
            client.download(uri, temp, null);
            return packages.importFile(temp,
                checksum,
                SpkOriginInput.upstream(null, runId, uri.getHost()));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private URI sourceUri(String address) {
        try {
            return URI.create(address);
        } catch (IllegalArgumentException exception) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
    }

    /**
     * 按已确认地址和目标，从已配置套件源中导入最新的唯一版本。
     *
     * @param id 套件源配置标识
     * @param address 流水线修订固定的套件源地址
     * @param packageId DSM 套件标识
     * @param target 查询目标
     * @param useDownloadToken 是否按已登记的同站下载授权使用目录令牌
     * @return 已校验并入库的套件版本
     * @throws Exception 查询、下载或校验失败
     */
    public SpkArtifactDto fromCatalog(String id,
        String address,
        String packageId,
        ExternalCatalogTargetDto target,
        boolean useDownloadToken) throws Exception {
        return fromCatalog(null,
            id,
            address,
            packageId,
            target,
            useDownloadToken);
    }

    /**
     * 从指定运行的已确认目录下载并保留真实来源。
     *
     * @param runId 运行标识
     * @param id 套件源配置标识
     * @param address 修订固定的套件源地址
     * @param packageId 套件标识
     * @param target 查询目标
     * @param useDownloadToken 是否使用同站授权
     * @return 已校验并入库的制品
     * @throws Exception 查询、下载或校验失败
     */
    public SpkArtifactDto fromCatalog(String runId,
        String id,
        String address,
        String packageId,
        ExternalCatalogTargetDto target,
        boolean useDownloadToken) throws Exception {
        ExternalPackageDto selected = previewCatalog(id,
            address,
            packageId,
            target);
        ExternalMatrixSelectionDto selection = new ExternalMatrixSelectionDto(target,
            packageId,
            selected.version(),
            selected.md5(),
            selected.size(),
            useDownloadToken);
        return runId == null
            ? catalogs.importScheduledDraft(id, address, selection)
            : catalogs.importWorkflowDraft(id, address, selection, runId);
    }

    /** 查询所选目标最新的可验证来源版本。 */
    public ExternalPackageDto previewCatalog(String id,
        String address,
        String packageId,
        ExternalCatalogTargetDto target) {
        if (catalogs
                .list()
                .stream()
                .noneMatch(source ->
                        source.id().equals(id) && source.url().equals(address))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        List<ExternalPackageDto> candidates = catalogs
            .queryMatrix(id, List.of(target))
            .stream()
            .filter(match -> target.arch().equals(match.arch()))
            .map(ExternalCatalogMatchDto::entry)
            .filter(entry -> packageId.equals(entry.packageId()))
            .filter(entry -> SpkVersion.isNumeric(entry.version()))
            .sorted((first, second) ->
                SpkVersion.newestFirst(first.version(), second.version()))
            .toList();
        if (candidates.isEmpty()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CATALOG_SELECTION);
        }
        ExternalPackageDto selected = candidates.getFirst();
        if (selected.md5() == null ||
            (candidates.size() > 1 &&
                SpkVersion.compare(selected.version(),
                    candidates.get(1).version()) == 0)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CATALOG_SELECTION);
        }
        return selected;
    }
}
