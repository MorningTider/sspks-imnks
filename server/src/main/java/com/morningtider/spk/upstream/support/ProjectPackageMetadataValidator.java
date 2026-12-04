package com.morningtider.spk.upstream.support;

import com.morningtider.spk.upstream.dto.ProjectPackageMetadata;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.Base64;
import java.util.Iterator;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * 校验并规范化在上游项目中保存的可选 SPK 配置。
 */
public final class ProjectPackageMetadataValidator {

    private static final int MAX_ICON_BYTES = 256 * 1024;
    private static final int MAX_ICON_EDGE = 2048;

    private ProjectPackageMetadataValidator() {}

    /**
     * 校验署名、链接及图标。显式传入空值时返回空字符串，用于清除已有字段。
     *
     * @param draft 项目提交的元数据
     * @return 规范化的元数据
     */
    public static ProjectPackageMetadata validate(ProjectPackageMetadata draft) {
        String developer = name(draft.developer());
        String developerUrl = clean(draft.developerUrl());
        String publisher = name(draft.publisher());
        String iconPath = clean(draft.iconPath());
        String iconUpload = clean(draft.iconUpload());
        if ((!developerUrl.isEmpty() && !isWebUrl(developerUrl)) ||
            (!iconPath.isEmpty() && !isSourceIconPath(iconPath))) {
            throw new UpstreamException(UpstreamErrorCode.PACKAGE_METADATA_INVALID);
        }
        if (!iconUpload.isEmpty()) {
            validateImage(iconUpload);
        }
        return new ProjectPackageMetadata(developer,
            developerUrl,
            publisher,
            iconPath,
            iconUpload);
    }

    /**
     * 判断可写入 SPK 的网页链接。
     *
     * @param value 链接
     * @return HTTP 或 HTTPS 且地址不含用户凭证
     */
    public static boolean isWebUrl(String value) {
        if (value.isBlank() || value.length() > 2048) {
            return false;
        }
        try {
            URI url = URI.create(value);
            return (("https".equalsIgnoreCase(url.getScheme()) ||
                    "http".equalsIgnoreCase(url.getScheme())) &&
                url.getHost() != null &&
                url.getRawUserInfo() == null);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String name(String value) {
        String text = clean(value);
        if (text.length() > 120 ||
            text.codePoints().anyMatch(Character::isISOControl) ||
            text.contains("\u2028") ||
            text.contains("\u2029")) {
            throw new UpstreamException(UpstreamErrorCode.PACKAGE_METADATA_INVALID);
        }
        return text;
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private static boolean isSourceIconPath(String path) {
        if (path.length() > 512 ||
            path.contains("\\") ||
            path.contains(":") ||
            path.codePoints().anyMatch(Character::isISOControl)) {
            return false;
        }
        for (String part : path.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) {
                return false;
            }
        }
        return path.toLowerCase(Locale.ROOT).matches("(?s).+[.](png|jpe?g)");
    }

    private static void validateImage(String value) {
        if (value.length() > ((MAX_ICON_BYTES + 2) / 3) * 4) {
            throw new UpstreamException(UpstreamErrorCode.PACKAGE_ICON_INVALID);
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(value);
            if (bytes.length > MAX_ICON_BYTES) {
                throw new UpstreamException(UpstreamErrorCode.PACKAGE_ICON_INVALID);
            }
            try (MemoryCacheImageInputStream image =
                    new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(image);
                if (!readers.hasNext()) {
                    throw new UpstreamException(UpstreamErrorCode.PACKAGE_ICON_INVALID);
                }
                ImageReader reader = readers.next();
                try {
                    reader.setInput(image);
                    String format = reader.getFormatName();
                    if ((!format.equalsIgnoreCase("png") &&
                            !format.equalsIgnoreCase("jpeg")) ||
                        reader.getWidth(0) > MAX_ICON_EDGE ||
                        reader.getHeight(0) > MAX_ICON_EDGE) {
                        throw new UpstreamException(UpstreamErrorCode.PACKAGE_ICON_INVALID);
                    }
                    reader.read(0);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException exception) {
            throw new UpstreamException(UpstreamErrorCode.PACKAGE_ICON_INVALID,
                exception);
        }
    }
}
