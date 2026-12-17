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
