import assert from "node:assert/strict";
import { test } from "node:test";
import { checkPackageInfo } from "../src/utils/packageInfoValidation.ts";

const info = [
    'package="demo"',
    'version="1.9-2"',
    'arch="geminilake"',
    'os_min_ver="7.0-40000"',
    'description_chs="媒体库"',
].join("\n");

test("Compose 要求唯一的 ContainerManager 最低构建号，保留项目声明的更高要求", () => {
    const draft = (field) => info + '\ninstall_dep_packages="' + field + '"';
    for (const field of [
        "ContainerManager>=1432",
        "Python3:ContainerManager>=1500:Lib>=1.0-2",
        "ContainerManager>=10000",
    ]) {
        assert.deepEqual(checkPackageInfo(draft(field), "", false, true), []);
    }
    for (const field of [
        "",
        "ContainerManager",
        "ContainerManager>=999",
        "ContainerManager>=1431",
        "ContainerManager>=1431.9",
        "ContainerManager>=1500beta",
        "ContainerManager<1500",
        "ContainerManager=1500",
        "ContainerManager>=1432:ContainerManager>=1400",
        "containermanager>=1500",
        "OtherContainerManager>=1500",
        "ContainerManager-addon>=1500",
        "ContainerManager>=" + "9".repeat(97),
    ]) {
        const [issue] = checkPackageInfo(draft(field), "", false, true);
        assert.equal(issue?.key, "install_dep_packages", field);
        assert.equal(issue.severity, "error");
        assert.equal(issue.line, 6);
    }
    assert.deepEqual(checkPackageInfo(draft("Python3")), []);
});

test("识别中英文简介、注释、空行、单双引号、转义和自定义字段", () => {
    const source = [
        "  # package=wrong",
        "",
        " package = 'demo' ",
        'version="beta"',
        "arch = 'extra AARCH64'",
        'os_min_ver="7.4.1-90080"',
        'description="电影 \\"A=B\\" #1 \\$5 \\\\ 中文"',
        "description_chs='中文与 \"English\"'",
        'extra_42="a=b"',
        'constructor="扩展字段"',
        'adminprotocol="https http"',
        'adminurl="/登录?filter[]=a%20b#入口"',
        'install_dep_packages="ffmpeg8>=8.0-1:Python3.14:lib<=2.1"',
        'dsmuidir="ui"',
        'dsmappname="SYNO.SDS.Other.App"',
    ].join("\r\n");
    assert.deepEqual(checkPackageInfo(source, info), []);
    assert.deepEqual(checkPackageInfo(info), []);
});

test("双引号内只还原平台支持的转义，单引号内保持原样", () => {
    const source = info + '\ndsmappname="App.\\$Example"';
    assert.deepEqual(
        checkPackageInfo(source, info + "\ndsmappname='App.$Example'"),
        [],
    );
    const [changed] = checkPackageInfo(
        source,
        info + "\ndsmappname='App.\\$Example'",
    );
    assert.equal(changed.key, "dsmappname");
    assert.equal(changed.severity, "warning");
});

test("将重复、未闭合引号、未加引号和非法键名定位到对应行", () => {
    const issues = checkPackageInfo(
        [
            info.replace('version="1.9-2"', 'version="1.9-2'),
            "# comment",
            ' package = "duplicate"',
            "description=no quotes",
            'bad-key="x"',
            'extra="ok"',
            "extra='duplicate'",
        ]
            .join("\n")
            .replaceAll("\n", "\r\n"),
    );
    assert.deepEqual(
        issues.map(({ line, key }) => [line, key]),
        [
            [2, "version"],
            [7, "package"],
            [8, "description"],
            [9, undefined],
            [11, "extra"],
        ],
    );
    assert.ok(issues.every(({ severity }) => severity === "error"));
});

test("平台会重写发布者主页，旧配方中的重复项和异常值不阻止保存", () => {
    const legacy = [
        info,
        'distributor_url="https://example.org/old"',
        "\tdistributor_url \t= 'https://example.org/duplicate'",
        " distributor_url = https://example.org/unquoted",
        'distributor_url="unfinished',
    ].join("\r\n");
    assert.deepEqual(checkPackageInfo(legacy, legacy), []);
    assert.deepEqual(
        checkPackageInfo(legacy.replace("媒体库", "新版媒体库"), legacy),
        [],
    );
});

test("发布者主页仍受原文限制，近似字段和其他行保留校验及行号", () => {
    const source = [
        info,
        "distributor_url=legacy",
        "distributor_url_extra=invalid",
        "Distributor_url=invalid",
        "distributor_url",
        'distributor_url="\0"',
        'version="1.0"',
    ].join("\n");
    const issues = checkPackageInfo(source);
    assert.deepEqual(
        issues.map(({ line, key }) => [line, key]),
        [
            [7, "distributor_url_extra"],
            [8, "Distributor_url"],
            [9, undefined],
            [10, undefined],
            [11, "version"],
        ],
    );
    assert.ok(issues.every(({ severity }) => severity === "error"));
    assert.match(issues[3].message, /NUL/);
    const oversized = (info + "\ndistributor_url=").padEnd(16385, "x");
    assert.match(checkPackageInfo(oversized)[0].message, /16384/);
});

test("保存时需要基础声明和任一简介，允许继承开发者与发布者", () => {
    const issues = checkPackageInfo("");
    assert.deepEqual(issues.map(({ key }) => key).sort(), [
        "arch",
        "description",
        "os_min_ver",
        "package",
        "version",
    ]);
    assert.ok(
        issues.every(
            ({ line, severity }) => line === 1 && severity === "error",
        ),
    );
    assert.deepEqual(
        checkPackageInfo(info.replace("description_chs", "description")),
        [],
    );
    for (const [from, to, key] of [
        ["demo", "a/b", "package"],
        ["demo", "a".repeat(129), "package"],
        ["媒体库", "  ", "description_chs"],
        ["geminilake", "mips", "arch"],
        ["7.0-40000", "7.0-39999", "os_min_ver"],
        ["7.0-40000", "7.4.1", "os_min_ver"],
    ]) {
        const [issue] = checkPackageInfo(info.replace(from, to));
        assert.equal(issue.key, key);
        assert.equal(issue.severity, "error");
    }
    for (const arch of [
        "x86_64",
        "armv8",
        "rtd1296",
        "rtd1619b",
        "noarch",
        "other x86_64",
    ]) {
        assert.deepEqual(
            checkPackageInfo(info.replace("geminilake", arch)),
            [],
        );
    }
});

test("沿用平台的 INFO 长度限制，拒绝 NUL", () => {
    const limit = (info + "\n#").padEnd(16384, "a");
    assert.deepEqual(checkPackageInfo(limit), []);
    assert.equal(checkPackageInfo(limit + "a")[0].severity, "error");
    assert.equal(checkPackageInfo(info + "\n#\0")[0].line, 6);
});

test("校验入口、依赖和 DSM 版本范围，保留合法的路径、空值和依赖条件", () => {
    for (const [key, values] of [
        ["adminport", ["0", "65536", "123456", "abc"]],
        ["adminprotocol", ["ftp", "http  https"]],
        ["adminurl", ["//other", "https://other", "bad path", "%2g"]],
        ["install_dep_packages", ["ffmpeg8:", "a::b", "a>=v1", "app=1_2"]],
        ["os_max_ver", ["7.1", "7.0.3-39999"]],
    ]) {
        for (const value of values) {
            const issues = checkPackageInfo(
                info + "\n" + key + '="' + value + '"',
            );
            assert.equal(issues.length, 1, value);
            assert.equal(issues[0].severity, "error");
            assert.equal(issues[0].key, key);
            assert.equal(issues[0].line, 6);
        }
    }
    for (const row of [
        'adminport=""',
        'adminprotocol="http https"',
        'adminurl="/"',
        'adminurl="login"',
        'install_dep_packages="Py3:lib>1:db=2.0:util<3"',
        'install_dep_packages=""',
        'os_max_ver="7.4.1-90080"',
    ]) {
        assert.deepEqual(checkPackageInfo(info + "\n" + row), []);
    }
});

test("包名变化、端口冲突风险和已知 DSM 预检问题只作提示", () => {
    const source =
        info.replace("demo", "demo2") +
        '\nadminport="8080"\ndsmuidir="release/ui"';
    const issues = checkPackageInfo(source, info);
    assert.deepEqual(
        issues.map(({ line, key }) => [line, key]),
        [
            [1, "package"],
            [6, "adminport"],
            [7, "dsmuidir"],
        ],
    );
    assert.ok(issues.every(({ severity }) => severity === "warning"));
    assert.match(issues[1].message, /若.*8080.*可能.*冲突/);
    assert.match(issues[2].message, /DS920\+.*7\.4\.1.*ui\/config/);
});

test("多级目录提示核对目标 DSM，不对显式映射套用单路径检查", () => {
    const [nested] = checkPackageInfo(info + '\ndsmuidir="custom/ui"');
    assert.equal(nested.severity, "warning");
    assert.match(nested.message, /目标 DSM/);
    assert.doesNotMatch(nested.message, /DS920|失败/);
    for (const path of ["ui", "web", "ui:release/ui", "release/ui=ui"]) {
        assert.deepEqual(
            checkPackageInfo(info + '\ndsmuidir="' + path + '"', info),
            [],
        );
    }
});

test("标签版本不比较草稿版本高低，仍要求保存时提供版本声明", () => {
    const newer = info.replace("1.9-2", "1.10-1");
    const [warning] = checkPackageInfo(info, newer);
    assert.equal(warning.key, "version");
    assert.equal(warning.severity, "warning");
    assert.deepEqual(checkPackageInfo(newer, info), []);
    assert.deepEqual(checkPackageInfo(info, newer, true), []);
    const [missing] = checkPackageInfo(info.replace("1.9-2", ""), info, true);
    assert.equal(missing.severity, "error");
    assert.equal(missing.line, 2);
    assert.match(missing.message, /标签/);
});
