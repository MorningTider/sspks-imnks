package com.morningtider.spk.common.util;

import java.util.regex.Pattern;

/**
 * 识别不应进入外部工具或 AI 修复建议的命令、请求头和配置值。
 */
public final class SensitiveText {

    private static final Pattern ANSI = Pattern.compile("\\x1b\\[[0-9;?]*[ -/]*[@-~]");
    private static final String KEY =
        "(?:pass(?:word|wd)?|token|secret|api[_-]?key|access[_-]?key|private[_-]?key|authorization|cookie|credentials?|session[_-]?id|signature|x-amz-signature)";
    private static final Pattern SECRET = Pattern.compile("(?i)(?:--[a-z0-9_-]{0,128}" +
            KEY +
            "\\s+\\S+" +
            "|(?:^|\\s)(?:-u|--user)\\s*\\S+:\\S+" +
            "|\\b(?:bearer|basic)\\s+[a-z0-9_.+/=-]{6,}" +
            "|" +
            KEY +
            "[\"']?\\s*[:=]\\s*\\S+" +
            "|://[^/\\s]+@" +
            "|(?:github_pat_|gh[pousr]_|\\bsk-|sspks_mcp_)[a-z0-9_-]{8,}" +
            "|/api/public/(?:acceptance|channels)/[a-z0-9_-]+" +
            "|-----BEGIN [A-Z ]*PRIVATE KEY)");

    private SensitiveText() {}

    /**
     * 在截取片段或生成摘要前检查完整文本，兼容终端颜色和转义的 JSON。
     *
     * @param value 可能包含凭证的文本
     * @return 文本包含可识别的凭证
     */
    public static boolean containsCredentials(String value) {
        if (value == null) return false;
        String plain =
            value.indexOf('\u001b') < 0
                ? value
                : ANSI.matcher(value).replaceAll("");
        if (plain.contains("\\\"")) plain = plain.replace("\\\"", "\"");
        return SECRET.matcher(plain).find();
    }
}
