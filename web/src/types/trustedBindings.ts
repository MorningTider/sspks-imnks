export interface TrustedBinding {
    packageId: string;
    rule: string;
    phase: "build" | "verify" | "upgrade";
    platform: string;
    source: "BASELINE" | "OPERATOR";
    protocol: "MIGRATION" | "POSTGRES" | "HTTP";
    activeRevision?: number | null;
    latestRevision?: number | null;
}

export interface BindingRevision {
    revision: number;
    author: string;
    createdAt: number;
    approvedBy?: string | null;
    approvedAt?: number | null;
    restoredFrom?: number | null;
}

export interface BindingField {
    path: string;
    label: string;
    group: string;
    type: "string" | "integer";
    minimum?: number | null;
    maximum?: number | null;
}

export type BindingValues = Record<string, string | number>;

export interface BindingDetail {
    packageId: string;
    activeRevision: number;
    latestRevision: number;
    history: BindingRevision[];
    fields: BindingField[];
    values: BindingValues;
}
