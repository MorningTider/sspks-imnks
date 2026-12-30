import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    canIssue,
    canExport,
    checkRecord,
    proofText,
    certificateText,
    confirmationMatches,
} from "../src/utils/signing.ts";
const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, ws: false, watch: null },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const base = "/api/admin/signing";
const admin = "pages/AdminSigningPage";
const panel = "components/ArtifactSignaturePanel";
const cert = {
    id: "cert+1",
    fingerprint: "a".repeat(64),
    status: "ACTIVE",
    subject: "test",
    creator: "admin",
    createdAt: 1700000000000,
    expiresAt: 2300000000000,
    signedCount: 1,
};
const retired = {
    ...cert,
    id: "retired",
    fingerprint: "c".repeat(64),
    status: "RETIRED",
};
const initial = {
    enabled: false,
    masterKeyConfigured: true,
    masterKeySource: "ENVIRONMENT",
    preflight: { publishedCount: 2, blockedCount: 1, reviewId: "review-key" },
    keytoolAvailable: true,
    unsignedCount: 7,
    validCount: 0,
    invalidCount: 0,
    revokedCount: 0,
    certificates: [],
};
const enabled = {
    ...initial,
    enabled: true,
    activeCertificateId: cert.id,
    certificates: [cert],
};
const row = {
    artifactId: "spk+1",
    packageId: "service",
    arch: "x86_64",
    sizeBytes: 23,
    version: "1",
    sha256: "b".repeat(64),
    status: "UNSIGNED",
    integrity: "MATCH",
    enabled: true,
    canSign: true,
    activeCertificateId: cert.id,
    activeFingerprint: cert.fingerprint,
};
const signed = {
    ...row,
    status: "VALID",
    canSign: false,
    certificateId: cert.id,
    fingerprint: cert.fingerprint,
    certificateStatus: "ACTIVE",
    signer: "admin",
    signedAt: 1700000000010,
};
const props = { artifactId: row.artifactId, sha256: row.sha256 };
const artifactPath = base + "/artifacts/spk%2B1";
const pem = {
    id: cert.id,
    fingerprint: cert.fingerprint,
    certificatePem:
        "-----BEGIN CERTIFICATE-----\ndGVzdA==\n-----END CERTIFICATE-----\n",
    publicKeyPem:
        "-----BEGIN PUBLIC KEY-----\ndGVzdA==\n-----END PUBLIC KEY-----\n",
};
const confirm = await vite.ssrLoadModule("/src/utils/adminConfirmation.ts");
async function view(path, props = {}) {
    const page = (await vite.ssrLoadModule("/src/" + path + ".vue")).default;
    let state;
    const wrapper = {
        ...page,
        setup(p, ctx) {
            state ??= page.setup(p, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}
function api(t, reply) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const method = options.method ?? "GET";
        if (method !== "GET")
            assert.equal(options.headers.get("X-CSRF"), "test");
        assert.equal(options.cache, "no-store");
        const body = options.body ? JSON.parse(options.body) : undefined;
        calls.push({ url, method, body });
        const data = reply(url, body);
        return data instanceof Response ? data : Response.json({ data });
    });
    return calls;
}
test("签名列表和详情的记录不能代替实际 SPK 文件核验", async (t) => {
    const calls = api(t, () => ({ ...signed, integrity: "UNKNOWN" }));
    const { state, render } = await view(panel, props);
    await state.inspect();
    assert.match(await render(), /尚未核验文件/);
    assert.doesNotMatch(await render(), /导出独立证明|签发独立签名/);
    await state.download();
    await state.sign();
    assert.deepEqual(
        calls.map((c) => c.url),
        [artifactPath],
    );
    assert.throws(() =>
        checkRecord(
            { ...row, artifactId: "else" },
            props.artifactId,
            row.sha256,
        ),
    );
    assert.throws(() => checkRecord(row, row.artifactId, "1".repeat(64)));
});
test("即使文件摘要一致，来源受限时仍说明首次入库要求并禁止补签", async (t) => {
    const calls = api(t, () => ({ ...row, sourceBlocked: true }));
    const { state, render } = await view(panel, props);
    await state.inspect(true);
    const page = await render();
    assert.match(page, /首次入库凭据/);
    assert.match(page, /不会改变历史包的来源/);
    assert.doesNotMatch(page, /签发独立签名/);
    await state.sign();
    assert.deepEqual(
        calls.map((call) => call.url),
        [artifactPath + "/verify"],
    );
});
test("生成主密钥不接收密钥值或路径，正式启用需要另行确认", async (t) => {
    const calls = api(t, () => ({ ...initial, masterKeySource: "MANAGED" }));
    const { state, render } = await view(admin);
    for (const status of [
        initial,
        enabled,
        { ...initial, masterKeyConfigured: false, masterKeySource: "INVALID" },
        { ...enabled, masterKeyConfigured: false, masterKeySource: "MISSING" },
    ]) {
        state.apply(status);
        await state.generate();
        assert.doesNotMatch(await render(), /生成签名主密钥/);
    }
    state.apply({
        ...initial,
        masterKeyConfigured: false,
        masterKeySource: "MISSING",
    });
    assert.match(await render(), /生成签名主密钥/);
    const cancel = state.generate();
    assert.match(confirm.pendingConfirmation.value.message, /不会启用签名/);
    confirm.finishAdminConfirmation(false);
    await cancel;
    assert.equal(calls.length, 0);
    const start = state.generate();
    confirm.finishAdminConfirmation(true);
    await start;
    const page = await render();
    assert.match(page, /\.sspks-signing\/master\.key/);
    assert.match(page, /1 个制品受来源策略限制/);
    assert.match(page, /2 个已发布/);
    assert.doesNotMatch(page, /生成签名主密钥/);
    state.understood.value = true;
    await state.initialize();
    assert.deepEqual(calls, [
        {
            url: base + "/master-key",
            body: { confirmed: true },
            method: "POST",
        },
    ]);
    assert.equal(state.backedUp.value, false);
});
test("启用需有效环境、风险知悉及二次确认，取消不写入", async (t) => {
    const calls = api(t, () => enabled);
    const { state, render } = await view(admin);
    state.apply(initial);
    assert.match(await render(), /历史包将停止供源，启用后无法关闭/);
    await state.initialize();
    for (const option of ["masterKeyConfigured", "keytoolAvailable"]) {
        state.apply({ ...initial, [option]: false });
        state.understood.value = true;
        await state.initialize();
    }
    assert.equal(calls.length, 0);
    state.apply(initial);
    state.understood.value = true;
    await state.initialize();
    assert.equal(calls.length, 0);
    state.backedUp.value = true;
    const cancel = state.initialize();
    assert.match(confirm.pendingConfirmation.value.message, /7 个未签名/);
    confirm.finishAdminConfirmation(false);
    await cancel;
    assert.equal(calls.length, 0);
    const start = state.initialize();
    confirm.finishAdminConfirmation(true);
    await start;
    assert.deepEqual(calls, [
        {
            url: base + "/initialize",
            body: {
                confirmed: true,
                backupConfirmed: true,
                reviewId: "review-key",
            },
            method: "POST",
        },
    ]);
    assert.doesNotMatch(await render(), /我已了解/);
    assert.match(await render(), /轮换证书/);
});
test("轮换绑定当前证书 ID，仅已退役可撤销，需原因及二次确认", async (t) => {
    const calls = api(t, (url) =>
        url.endsWith("/rotate")
            ? { ...enabled, certificates: [cert, retired] }
            : enabled,
    );
    const { state, render } = await view(admin);
    state.apply(enabled);
    await state.revoke(cert);
    assert.equal(calls.length, 0);
    const change = state.rotate();
    confirm.finishAdminConfirmation(true);
    await change;
    assert.match(await render(), /撤销证书/);
    state.editRevoke(retired);
    await state.revoke(retired);
    assert.equal(calls.length, 1);
    state.reason.value = "设备更新";
    const revoke = state.revoke(retired);
    confirm.finishAdminConfirmation(true);
    await revoke;
    assert.deepEqual(
        calls.map((c) => c.body),
        [
            { certificateId: cert.id, confirmed: true },
            { certificateId: retired.id, reason: "设备更新", confirmed: true },
        ],
    );
    assert.equal(state.reason.value, "");
});
test("未签、退役与撤销后的文件可显式换签，损坏、过期及在用签名禁止重签", () => {
    const old = {
        ...signed,
        canSign: true,
        certificateId: retired.id,
        certificateStatus: "RETIRED",
    };
    for (const data of [
        row,
        old,
        { ...old, status: "REVOKED", certificateStatus: "REVOKED" },
    ]) {
        assert.equal(canIssue(data), true);
        for (const overrides of [
            { status: "INVALID" },
            { integrity: "UNKNOWN" },
            { integrity: "MISMATCH" },
            { enabled: false },
            { canSign: false },
            { activeCertificateId: null },
            { activeFingerprint: null },
        ])
            assert.equal(canIssue({ ...data, ...overrides }), false);
    }
    assert.equal(canIssue({ ...signed, canSign: true }), false);
    assert.equal(canExport(old), true);
    assert.equal(canExport({ ...signed, certificateStatus: "REVOKED" }), false);
    assert.equal(canExport({ ...signed, integrity: "MISMATCH" }), false);
    assert.equal(
        confirmationMatches(row.sha256, row.sha256.toUpperCase()),
        true,
    );
});
test("签发时二次核对摘要，匹配后提交制品 ID、活动证书和摘要，拒绝错配结果", async (t) => {
    const calls = api(t, (url) => (url.endsWith("/sign") ? signed : row));
    const { state, render } = await view(panel, props);
    await state.inspect(true);
    state.digest.value = "wrong";
    await state.sign();
    assert.equal(calls.length, 1);
    state.digest.value = row.sha256;
    const start = state.sign();
    confirm.finishAdminConfirmation(true);
    await start;
    assert.deepEqual(calls, [
        { url: artifactPath + "/verify", method: "POST", body: {} },
        {
            url: artifactPath + "/sign",
            method: "POST",
            body: {
                certificateId: cert.id,
                sha256: row.sha256,
                confirmed: true,
            },
        },
    ]);
    assert.equal(state.digest.value, "");
    assert.match(await render(), /导出独立证明/);
    await state.sign();
    assert.equal(calls.length, 2);
});
test("签发时证书被换或失败后必须重新核验", async (t) => {
    const calls = api(t, (url) =>
        url.endsWith("/sign") ? { ...signed, certificateId: "other" } : row,
    );
    const { state, render } = await view(panel, props);
    await state.inspect(true);
    state.digest.value = row.sha256;
    const start = state.sign();
    confirm.finishAdminConfirmation(true);
    await start;
    assert.match(await render(), /无法确认签发结果/);
    assert.equal(state.checked.value, false);
    await state.sign();
    assert.equal(calls.length, 2);
});
test("证书仅可导出对应的公开 PEM，独立证明保持清单 UTF-8 文本且校验关联字段", () => {
    assert.equal(certificateText(cert, pem, "certificate"), pem.certificatePem);
    assert.equal(certificateText(cert, pem, "key"), pem.publicKeyPem);
    assert.throws(() => certificateText(cert, { ...pem, id: "wrong" }, "key"));
    assert.throws(() =>
        certificateText(
            cert,
            {
                ...pem,
                publicKeyPem:
                    "-----BEGIN PRIVATE KEY-----\nQQ==\n-----END PRIVATE KEY-----",
            },
            "key",
        ),
    );
    const manifest =
        JSON.stringify({ ...signed, note: "测试" }, null, 4) + "\n";
    const source = { ...pem, manifest, signature: "Zg==", extra: "never" };
    const result = JSON.parse(proofText(signed, source));
    assert.equal(result.manifest, manifest);
    assert.equal(result.extra, undefined);
    assert.equal(result.id, undefined);
    for (const key of [
        "sha256",
        "artifactId",
        "certificateId",
        "fingerprint",
        "signer",
        "signedAt",
        "arch",
        "version",
        "packageId",
        "sizeBytes",
    ])
        assert.throws(() =>
            proofText(signed, {
                ...source,
                manifest: JSON.stringify({ ...signed, [key]: "other" }),
            }),
        );
});
const packagesPath = base + "/packages";
const listPath = "components/SigningArtifactList";
const group = {
    packageId: "demo+one",
    latestVersion: "2.10-1",
    versionCount: 2,
    unsignedCount: 3,
    invalidCount: 0,
    revokedCount: 0,
    validCount: 0,
};
const pageOf = (items, page = 1, total = items.length) => ({
    items,
    page,
    total,
    pageSize: 20,
});
test("签名记录按套件翻页，查看版本保留筛选，逐个架构处理后返回原页", async (t) => {
    const records = [
        { ...row, packageId: group.packageId, version: "2.10-1" },
        {
            ...row,
            packageId: group.packageId,
            version: "2.10-1",
            artifactId: "abc",
            arch: "armv8",
            sourceBlocked: true,
        },
        {
            ...row,
            packageId: group.packageId,
            version: "2.9-1",
            artifactId: "def",
        },
    ];
    const calls = api(t, (url) => {
        if (url.startsWith(packagesPath + "/versions?")) return pageOf(records);
        if (url.startsWith(packagesPath + "?")) return pageOf([group], 2, 21);
        if (url.includes("?"))
            return { total: 1, items: [row], page: 1, size: 20 };
        return pem;
    });
    const { state, render } = await view(listPath, { refreshKey: 1 });
    state.filter.value = "UNSIGNED";
    await state.load(2);
    const summary = await render();
    assert.match(summary, /查看版本/);
    assert.match(summary, /2\.10-1/);
    assert.match(summary, /未签名\s*3/);
    assert.doesNotMatch(summary, /签名有效\s*0/);
    await state.openVersions(group.packageId);
    const versions = await render();
    assert.match(versions, /armv8/);
    assert.match(versions, /来源不符合/);
    assert.equal(versions.match(/aria-label="查看与处理/g)?.length, 3);
    state.show(state.data.value.items[1]);
    assert.equal(state.selected.value.artifactId, "abc");
    state.open.value = false;
    await state.back();
    assert.match(await render(), /查看版本/);
    const client = await vite.ssrLoadModule("/src/api/signing.ts");
    await client.signaturePage(1, "UNSIGNED");
    await client.exportCertificate(cert.id);
    await client.exportProof(row.artifactId);
    assert.deepEqual(
        calls.map((c) => c.url),
        [
            packagesPath + "?status=UNSIGNED&page=2&size=20",
            packagesPath +
                "/versions?status=UNSIGNED&page=1&size=20&packageId=demo%2Bone",
            packagesPath + "?status=UNSIGNED&page=2&size=20",
            base + "/artifacts?status=UNSIGNED&page=1&size=20",
            base + "/certificates/cert%2B1",
            artifactPath + "/manifest",
        ],
    );
});
test("签名列表空结果和读取失败可重试，旧请求不会覆盖新选择", async (t) => {
    let respond;
    t.mock.method(globalThis, "fetch", async (url) => {
        if (url.includes("status=VALID"))
            return Response.json({ data: pageOf([]) });
        if (url.includes("status=INVALID"))
            return Response.json({ msg: "读取失败" }, { status: 500 });
        if (url.includes("status=UNSIGNED"))
            return new Promise((resolve) => {
                respond = resolve;
            });
        return Response.json({
            data: pageOf([{ ...group, packageId: "another", invalidCount: 2 }]),
        });
    });
    const { state, render } = await view(listPath, { refreshKey: 1 });
    state.filter.value = "INVALID";
    await state.first();
    assert.match(await render(), /读取失败/);
    state.filter.value = "VALID";
    await state.first();
    assert.match(await render(), /没有符合条件/);
    state.filter.value = "UNSIGNED";
    const stale = state.first();
    assert.match(await render(), /正在读取/);
    state.filter.value = "ALL";
    await state.first();
    respond(Response.json({ data: pageOf([group]) }));
    await stale;
    const html = await render();
    assert.match(html, /another/);
    assert.match(html, /签名无效\s*2/);
    assert.doesNotMatch(html, /demo\+one/);
});
