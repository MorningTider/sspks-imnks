import assert from "node:assert/strict";
import { test } from "node:test";
import {
    fieldIsLinked,
    formatInfoLine,
    infoFieldOwner,
    parseInfoLine,
    readInfoField,
    upgradeBackupScope,
    writeInfoField,
} from "../src/utils/packageInfo.ts";

test("升级清理按套件 ID 说明范围，不误选官方版或未适配的套件", () => {
    const info = '# package="EmbyServerSSPKS"\npackage = "bookorbit-native"';
    assert.match(
        upgradeBackupScope(readInfoField(info, "package")),
        /不含外部数据库/,
    );
    for (const id of [
        "EmbyServerSSPKS",
        "MoviePilot",
        "siyuan-native",
        "qBittorrent",
    ]) {
        assert.ok(upgradeBackupScope(id));
    }
    for (const id of ["EmbyServer", "demo", "qBittorrent-extra", ""]) {
        assert.equal(upgradeBackupScope(id), undefined);
    }
});

test("固定字段的来源独立于字典，自定义字段和 DSM 桌面参数允许扩展", () => {
    for (const key of [
        "package",
        "version",
        "arch",
        "os_min_ver",
        "changelog",
    ]) {
        assert.equal(infoFieldOwner(key), "基础信息");
    }
    assert.equal(infoFieldOwner("install_dep_packages"), "从属套件");
    for (const key of [
        "displayname",
        "description",
        "description_chs",
        "adminport",
        "adminprotocol",
        "adminurl",
    ]) {
        assert.equal(infoFieldOwner(key), "显示信息与打开入口");
    }
    for (const key of [
        "custom_field",
        "dsmuidir",
        "dsmappname",
        "constructor",
    ]) {
        assert.equal(infoFieldOwner(key), undefined);
    }
});

test("手动日志和自定义说明共用 changelog，编辑时保留原位置和其他属性", () => {
    assert.equal(fieldIsLinked("changelog"), true);
    assert.equal(fieldIsLinked("changelog", true), true);
    const source = "package='demo'\r\nchangelog='旧日志'\r\ncustom='value'\r\n";
    const value = '修复 "搜索" 中的 $ 符号';
    const changed = writeInfoField(source, "changelog", value);
    assert.equal(readInfoField(changed, "changelog"), value);
    assert.equal(changed.match(/^changelog=/gm).length, 1);
    assert.equal(
        writeInfoField(changed, "changelog", ""),
        "package='demo'\r\ncustom='value'\r\n",
    );
});

test("仅允许定位现有署名表单，自动生成的发布者主页始终只读", () => {
    for (const key of ["maintainer", "maintainer_url", "distributor"]) {
        assert.equal(fieldIsLinked(key, true), true);
        assert.equal(infoFieldOwner(key, false), "项目署名");
        assert.equal(fieldIsLinked(key, false), false);
    }
    assert.equal(infoFieldOwner("distributor_url", true), "平台生成");
    assert.equal(fieldIsLinked("distributor_url", true), false);
    assert.equal(fieldIsLinked("install_dep_packages"), true);
});

test("空行和注释保留原文，单引号内的等号和反斜杠按原样读取", () => {
    for (const raw of ["", " \t\r", "  # arch=x86_64", "; version='1'"]) {
        assert.deepEqual(parseInfoLine(raw), {
            raw,
            name: undefined,
            value: "",
        });
    }
    const raw = "  extra_42 = '中文 #1=a\\$b' \r";
    assert.deepEqual(parseInfoLine(raw), {
        raw,
        name: "extra_42",
        value: "中文 #1=a\\$b",
    });
});

test("格式化时转义反斜杠、双引号、美元符和反引号，保留缩进和回车", () => {
    const value = '电影 "A" \\ $5 `demo`';
    const row = formatInfoLine("description", value, "\t description='old'\r");
    assert.equal(row, '\t description="电影 \\"A\\" \\\\ \\$5 \\`demo\\`"\r');
    assert.equal(parseInfoLine(row).value, value);
});

test("表单修改和清空字段时保留注释、空行、自定义参数和 CRLF", () => {
    const before = "# 套件信息\r\n\r\n  extra = 'a=b'\r\n";
    const after = '; adminport="9000"\r\narch="noarch"\r\n';
    const source = before + "  adminport = '8080'\r\n" + after;
    const changed = writeInfoField(source, "adminport", "8081");
    assert.equal(changed, before + '  adminport="8081"\r\n' + after);
    assert.equal(readInfoField(changed, "adminport"), "8081");
    assert.equal(writeInfoField(changed, "adminport", ""), before + after);
});

test("同名参数只读写最后一项，清空后仍能读到前一项", () => {
    const earlier = 'package="first"\npackage_alias="alias"\n';
    const source = earlier + "package = 'second'\n";
    assert.equal(readInfoField(source, "package"), "second");
    const changed = writeInfoField(source, "package", "third");
    assert.equal(changed, earlier + 'package="third"\n');
    const removed = writeInfoField(changed, "package", "");
    assert.equal(removed, earlier);
    assert.equal(readInfoField(removed, "package"), "first");
});

test("新增字段沿用换行符并补齐行尾，清空不存在的字段不改变原文", () => {
    assert.equal(writeInfoField("", "package", "demo"), 'package="demo"\n');
    const source = 'package="demo"\r\narch="noarch"';
    assert.equal(readInfoField(source, "version"), "");
    assert.equal(writeInfoField(source, "version", ""), source);
    const added = writeInfoField(source, "version", "1.0-1");
    assert.equal(added, source + '\r\nversion="1.0-1"\r\n');
    assert.equal(
        writeInfoField(added, "dsmuidir", "ui"),
        added + 'dsmuidir="ui"\r\n',
    );
});
