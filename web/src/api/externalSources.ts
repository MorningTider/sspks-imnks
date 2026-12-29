import { request } from "./request";
import type { PublicationTarget } from "./deviceAcceptance";

export interface ExternalPackage {
    packageId: string;
    displayName: string;
    version: string;
    downloadUrl: string;
    size: number | null;
    md5: string | null;
}

export function previewExternalCatalog(catalog: File) {
    const form = new FormData();
    form.append("catalog", catalog);
    return request<ExternalPackage[]>("/api/admin/sources/preview", {
        method: "POST",
        body: form,
    });
}

export function importExternalPackage(
    catalog: File,
    index: number,
    file: File,
) {
    const form = new FormData();
    form.append("catalog", catalog);
    form.append("index", String(index));
    form.append("file", file);
    return request("/api/admin/sources/import", {
        method: "POST",
        body: form,
    });
}

interface ExternalImport {
    sourceUrl: string;
    md5: string;
    sha256: string;
    importedAt: number;
}

export function getExternalImportSources(artifactId: string) {
    return request<ExternalImport[]>(
        "/api/admin/sources/artifacts/" + encodeURIComponent(artifactId),
    );
}

export function fetchExternalCatalog(url: string, firmware: string) {
    return request<string>("/api/admin/sources/fetch", {
        method: "POST",
        body: new URLSearchParams({ url, firmware }),
    });
}

export function importRemoteExternalPackage(catalog: File, index: number) {
    const form = new FormData();
    form.append("catalog", catalog);
    form.append("index", String(index));
    form.append("redistributionConfirmed", "true");
    return request("/api/admin/sources/import-remote", {
        method: "POST",
        body: form,
    });
}

export interface ExternalSourceConfiguration {
    id: string;
    name: string;
    url: string;
    firmware: string;
    model?: string | null;
}

const configurationsPath = "/api/admin/sources/configurations";

export function fetchSavedExternalCatalog(id: string) {
    return request<string>(
        configurationsPath + "/" + encodeURIComponent(id) + "/fetch",
        { method: "POST" },
    );
}

export async function readExternalCatalogSnapshot(
    snapshot: string | null | undefined,
) {
    const file = catalogSnapshotFile(snapshot);
    const items = (await previewExternalCatalog(file)) ?? [];
    return { file, items };
}

function catalogSnapshotFile(snapshot: string | null | undefined) {
    if (!snapshot) throw new Error("远程套件目录为空。");
    const bytes = Uint8Array.from(atob(snapshot), (character) =>
        character.charCodeAt(0),
    );
    return new File([bytes], "remote-catalog.json", {
        type: "application/json",
    });
}

export function listExternalSourceConfigurations() {
    return request<ExternalSourceConfiguration[]>(configurationsPath);
}

export function saveExternalSourceConfiguration(
    id: string,
    configuration: Omit<ExternalSourceConfiguration, "id"> & { token?: string },
) {
    return request<ExternalSourceConfiguration>(
        configurationsPath + (id ? "/" + encodeURIComponent(id) : ""),
        {
            method: id ? "PUT" : "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(configuration),
        },
    );
}

export function importSavedExternalPackage(
    id: string,
    index: number,
    { packageId, version, md5 }: ExternalPackage,
) {
    return request(
        configurationsPath +
            "/" +
            encodeURIComponent(id) +
            "/import-authenticated?redistributionConfirmed=true",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ index, packageId, version, md5 }),
        },
    );
}

export interface CatalogTarget {
    unique: string;
    arch: string;
    firmware: string;
}

export interface CatalogMatch {
    entry: ExternalPackage;
    arch: string;
    targets: CatalogTarget[];
}

export function queryExternalCatalogMatrix(
    id: string,
    targets: CatalogTarget[],
) {
    return request<CatalogMatch[]>(
        configurationsPath + "/" + encodeURIComponent(id) + "/matrix",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(targets),
        },
    );
}

export function loadExternalCatalogMatrix(id: string) {
    return request<CatalogTarget[]>(
        configurationsPath + "/" + encodeURIComponent(id) + "/matrix",
    );
}

export function saveExternalCatalogMatrix(
    id: string,
    targets: CatalogTarget[],
) {
    return request<CatalogTarget[]>(
        configurationsPath + "/" + encodeURIComponent(id) + "/matrix",
        {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(targets),
        },
    );
}

export function importExternalMatrixPackage(
    id: string,
    target: CatalogTarget,
    { packageId, version, md5, size }: ExternalPackage,
    useDownloadToken: boolean,
) {
    return request(
        configurationsPath + "/" + encodeURIComponent(id) + "/matrix/import",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                target,
                packageId,
                version,
                md5,
                size,
                useDownloadToken,
                redistributionConfirmed: true,
            }),
        },
    );
}

export interface ExternalSourceSync {
    intervalMinutes: number;
    nextCheck: number | null;
    checkedAt: number | null;
    outcome: "FIRST" | "UNCHANGED" | "CHANGED" | "FAILED" | null;
    errorCode: string | null;
    variantCount: number;
    removedCount: number;
}

export function externalSourceSync(id: string, intervalMinutes?: number) {
    const path = configurationsPath + "/" + encodeURIComponent(id) + "/sync";
    return request<ExternalSourceSync>(
        path,
        intervalMinutes === undefined
            ? undefined
            : {
                  method: "PUT",
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify({ intervalMinutes }),
              },
    );
}

export interface ExternalDraftRule {
    id: string;
    packageId: string;
    arch: string;
    useDownloadToken: boolean;
    lastVersion: string | null;
    active: boolean;
    publishFirmware: string | null;
    publishTarget: PublicationTarget | null;
}

function draftRulesPath(id: string) {
    return configurationsPath + "/" + encodeURIComponent(id) + "/draft-rules";
}

export function listExternalDraftRules(id: string) {
    return request<ExternalDraftRule[]>(draftRulesPath(id));
}

export function saveExternalDraftRule(
    id: string,
    rule: Pick<
        ExternalDraftRule,
        | "packageId"
        | "arch"
        | "useDownloadToken"
        | "publishFirmware"
        | "publishTarget"
    >,
) {
    return request<ExternalDraftRule>(draftRulesPath(id), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...rule, redistributionConfirmed: true }),
    });
}

export function deleteExternalDraftRule(id: string, ruleId: string) {
    return request(draftRulesPath(id) + "/" + encodeURIComponent(ruleId), {
        method: "DELETE",
    });
}

export interface ExternalCatalogPageEntry {
    index: number;
    item: ExternalPackage;
    arch: string | null;
    targets: CatalogTarget[];
}

const catalogPagesPath = "/api/admin/sources/catalog-pages";

export function createSavedCatalogPage(
    sourceId: string,
    targets?: CatalogTarget[],
) {
    return request<string>(
        catalogPagesPath + "/saved/" + encodeURIComponent(sourceId),
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(targets ?? []),
        },
    );
}

export function createTemporaryCatalogPage(
    url: string,
    firmware: string,
    model: string,
) {
    return request<string>(catalogPagesPath + "/temporary", {
        method: "POST",
        body: new URLSearchParams({ url, firmware, model }),
    });
}

export function createUploadedCatalogPage(catalog: File) {
    const form = new FormData();
    form.append("catalog", catalog);
    return request<string>(catalogPagesPath + "/upload", {
        method: "POST",
        body: form,
    });
}

export async function readCatalogPageFile(id: string) {
    const snapshot = await request<string>(
        catalogPagesPath + "/" + encodeURIComponent(id) + "/file",
    );
    return catalogSnapshotFile(snapshot);
}
