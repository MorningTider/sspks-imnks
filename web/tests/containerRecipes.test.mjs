import assert from "node:assert/strict";
import { test } from "node:test";
import {
    composeService,
    containerCandidates,
    layerCache,
    suggestInfo,
    withCache,
} from "../src/utils/containerRecipes.ts";

const docker = {
    file: "app/Containerfile",
    service: "",
    image: "alpine:3",
    target: "export",
    ports: ["8080", "4444/udp"],
    digest: "a".repeat(64),
    checks: [],
};
const app = {
    ...docker,
    file: "app/docker-compose.yml",
    service: "app",
    context: ".",
    ports: ["8181:8080"],
};
const db = { ...app, service: "db", context: "", ports: ["5432"] };

test("原生优先，只有允许容器部署的项目才能生成容器方案", () => {
    const native = containerCandidates([app, db, docker], false);
    assert.equal(native.length, 1);
    assert.match(native[0].command, /--file Containerfile --target export/);
    assert.equal(native[0].workDirectory, "app");
    const options = containerCandidates([app, db, docker], true);
    assert.equal(options[0].compose, false);
    assert.equal(options[1].port, "8181");
    assert.equal(options[1].executor, "buildkit-shell");
    assert.match(options[1].command, /docker-compose.yml a{64}$/);
    assert.match(options[2].command, /Containerfile a{64} 8080:8080$/);
    assert.equal(containerCandidates([db], true)[0].executor, "shell");
    assert.equal(containerCandidates([db], true)[0].port, "");
    assert.equal(
        containerCandidates([app, { ...db, ports: ["8001:8000"] }], true)[0]
            .port,
        "",
    );
});

test("无导出阶段时要求选择应用目录，含未解决项的 Compose 不生成半份清单", () => {
    assert.match(
        containerCandidates([{ ...docker, target: "" }], false)[0].command,
        /export_path:\?/,
    );
    assert.deepEqual(
        containerCandidates([db, { ...app, checks: ["需审核"] }], true),
        [],
    );
    assert.deepEqual(
        containerCandidates([{ ...app, file: "../compose.yml" }], true),
        [],
    );
    assert.deepEqual(
        containerCandidates([{ ...app, file: "compose.yml;id" }], true),
        [],
    );
    assert.deepEqual(
        containerCandidates([{ ...app, digest: "invalid" }], true),
        [],
    );
});

test("套件提示保留已有声明，不猜测多个端口和未知版本", () => {
    const draft = suggestInfo(
        "",
        "https://example.org/team/Media.git",
        "v1.2.3",
        "7.4-90080",
        "8181",
        true,
    );
    assert.match(draft, /package="media-compose"/);
    assert.match(draft, /version="1.2.3"/);
    assert.match(draft, /adminport="8181"/);
    const custom =
        'package="my-app"\ninstall_dep_packages="Python3"\nadminport="1234"';
    const amended = suggestInfo(custom, "", "", "", "4321", true);
    assert.equal(
        amended,
        custom.replace("Python3", "Python3:ContainerManager>=1432"),
    );
    assert.equal(suggestInfo(amended, "", "", "", "4321", true), amended);
    const strict = amended.replace(">=1432", ">=1500");
    assert.equal(suggestInfo(strict, "", "", "", "4321", true), strict);
    const insufficient = amended.replace(">=1432", ">=1431");
    assert.equal(
        suggestInfo(insufficient, "", "", "", "4321", true),
        insufficient,
    );
    assert.equal(composeService(""), "");
    assert.equal(composeService("123;id"), "");
    assert.match(composeService("8181"), /127.0.0.1:8181/);
    assert.doesNotMatch(
        suggestInfo("", "https://example.org/repo", "main", "", "", false),
        /version=|adminport=|ContainerManager/,
    );
});

test("缓存选择只添加一条可逆指令", () => {
    const command = "docker buildx build .";
    assert.equal(
        withCache(withCache(command, true), true),
        layerCache + command,
    );
    assert.equal(withCache(withCache(command, true), false), command);
});

import { chooseRecipe } from "../src/utils/recipeSelection.ts";
import { nativeServiceScript } from "../src/utils/nativeServiceScript.ts";
import { spawnSync } from "node:child_process";

const native = {
    ...docker,
    target: "",
    nativeLaunch: {
        directory: "opt/app",
        program: "bin/web",
        arguments: ["serve", "--data-dir=@data", "--port=8080"],
        environment: ["PORT"],
    },
};

test("原生服务的生成命令锁定清单，数据目录和启动工作目录与载荷一致", () => {
    const items = containerCandidates([native], true);
    const { item } = chooseRecipe(items, [], false);
    assert.equal(item.artifactPath, "sspks-native");
    assert.match(
        item.command,
        /sspks-native\.py Containerfile a{64} opt\/app bin\/web$/,
    );
    assert.equal(
        item.launch,
        'env PORT=8080 ./bin/web serve --data-dir="$SPK_DATA_DIR" --port=8080',
    );
    const script = nativeServiceScript(
        item.launch,
        "data",
        "",
        180,
        item.artifactPath,
    );
    assert.match(script, /cd "\$SYNOPKG_PKGDEST\/sspks-native"/);
    assert.match(script, /export SPK_DATA_DIR="\$SYNOPKG_PKGVAR"/);
    assert.equal(spawnSync("sh", ["-n"], { input: script }).status, 0);
});

test("拒绝将任意仓库参数和路径插入启停脚本", () => {
    for (const bad of [
        { directory: "../app" },
        { program: "bin/server; id" },
        { arguments: ["--password=test"] },
        { environment: ["PATH"] },
        { arguments: ["$(echo secret)"] },
    ]) {
        const items = containerCandidates(
            [{ ...native, nativeLaunch: { ...native.nativeLaunch, ...bad } }],
            false,
        );
        assert.equal(
            items.some((item) => item.launch),
            false,
        );
    }
});

test("自动选型遇到冲突、不完整扫描和受限 Compose 时不会拆解服务或覆盖草稿", () => {
    const list = containerCandidates([native, app, db], true);
    const { item } = chooseRecipe(list, [app.file], false);
    assert.equal(item.manifest, true);
    assert.equal(item.port, "8181");
    assert.equal(
        chooseRecipe(list, [app.file, "compose.yml"], false).item,
        undefined,
    );
    assert.equal(chooseRecipe(list, [app.file], true).item, undefined);
    assert.equal(
        chooseRecipe(
            containerCandidates([native, app], false),
            [app.file],
            false,
        ).item,
        undefined,
    );
    const source = { template: "npm", executor: "npm", workDirectory: "." };
    assert.equal(chooseRecipe([source], [], false).item, source);
    assert.equal(
        chooseRecipe([source, { ...source, template: "pnpm" }], [], false).item,
        undefined,
    );
    assert.equal(
        chooseRecipe([source, { ...source, workDirectory: "web" }], [], false)
            .item,
        undefined,
    );
    assert.equal(
        chooseRecipe([{ ...source, incomplete: true }], [], false).item,
        undefined,
    );
});

test("预载外部镜像需要固定摘要，并单独选择，挂载转换显式生效", () => {
    const fixed = {
        ...db,
        image: "postgres@sha256:" + "b".repeat(64),
        dataMounts: ["./db"],
    };
    const list = containerCandidates([fixed], true);
    assert.equal(list.length, 2);
    const preload = list.find((item) => item.optional);
    assert.equal(preload.executor, "buildkit-shell");
    assert.match(preload.command, / --map-data --preload$/);
    const { item } = chooseRecipe(list, [db.file], false);
    assert.equal(item.executor, "shell");
    assert.match(item.command, / --map-data$/);
    assert.equal(
        containerCandidates([db], true).some((item) => item.optional),
        false,
    );
});

import {
    parseInputs,
    withRuntimeDependency,
} from "../src/utils/containerRecipes.ts";
test("新配方启用兼容检查，原生入口区分 ELF、Python 和 Java", () => {
    const report = {
        ...native,
        compatibleDigest: "1".repeat(64),
        nativeLaunch: { ...native.nativeLaunch, runtime: "elf" },
    };
    const selected = containerCandidates([report], false)[0];
    assert.match(selected.command, /--runtime elf --compatible 1{64}$/);
    assert.match(selected.launch, /\.\/sspks-run/);
    const java = {
        ...report,
        nativeLaunch: {
            ...report.nativeLaunch,
            program: "web.jar",
            runtime: "java",
        },
    };
    const bundled = containerCandidates([java], false)[0];
    assert.equal(bundled.incomplete, false);
    assert.match(bundled.command, /--runtime java --bundle-runtime/);
    assert.match(bundled.launch, /\.\/sspks-run/);
    const item = containerCandidates([java], false, {
        executable: "/var/packages/jre17/target/bin/java",
    })[0];
    assert.match(item.launch, /bin\/java -jar .\/web.jar/);
    assert.match(
        withRuntimeDependency("", item.dependency),
        /install_dep_packages="jre17"/,
    );
    assert.equal(
        containerCandidates([java], false, {
            executable: "/usr/bin/java;id",
        })[0].incomplete,
        true,
    );
});
test("公开参数与明确选择的只读挂载可以写入 Compose 配方", () => {
    const item = containerCandidates(
        [app],
        true,
        parseInputs("", "PORT=8181 MODE=prod", "./config"),
    )[0];
    assert.match(
        item.command,
        /--set PORT=8181 --set MODE=prod --include-data .\/config/,
    );
    for (const key of ["TOKEN=hidden", "A=$(id)", "A=1;ls"])
        assert.throws(() => parseInputs("", key, ""));
    assert.throws(() => parseInputs("", "", "./../host"));
});

test("Node 生产环境随运行时打包，仅接受明确支持的环境值", () => {
    const make = (value) =>
        containerCandidates(
            [
                {
                    ...native,
                    nativeLaunch: {
                        ...native.nativeLaunch,
                        runtime: "node",
                        program: "main.js",
                        arguments: [],
                        environment: [value],
                    },
                },
            ],
            true,
        );
    const item = make("NODE_ENV=production").find((x) => x.launch);
    assert.equal(item.launch, "env NODE_ENV=production ./sspks-run");
    assert.match(item.command, /--runtime node --bundle-runtime/);
    assert.ok(!make("NODE_ENV=production; id").some((x) => x.launch));
});

test("根目录可排除示例清单，但不能跳过其他部署目录或有待核对项的根清单", () => {
    const root = { ...app, file:"compose.yaml" };
    const demo = { ...app, file:"examples/web/compose.yml" };
    const manifests = [demo.file,root.file];
    const list = containerCandidates([demo,root],true);
    assert.equal(chooseRecipe(list,manifests,false).item.manifestPath,root.file);
    assert.equal(chooseRecipe(list,[...manifests,"ops/compose.yml"],false).item,undefined);
    const blocked = containerCandidates([demo,{...root,checks:["待确认"]}],true);
    assert.equal(chooseRecipe(blocked,manifests,false).item,undefined);
    const entry = { ...native, file:"Dockerfile", nativeLaunch:{...native.nativeLaunch, runtime:"elf"} };
    const mixed = containerCandidates([demo,entry],true);
    assert.equal(chooseRecipe(containerCandidates([demo],true),[demo.file],false).item,undefined);
    assert.equal(chooseRecipe(containerCandidates([demo,entry],false),[demo.file],false).item.runtime,"elf");
    assert.equal(chooseRecipe(mixed,[demo.file],false).item.launch.includes("sspks-run"),true);
    assert.equal(chooseRecipe(mixed,["ops/compose.yml"],false).item,undefined);
});
