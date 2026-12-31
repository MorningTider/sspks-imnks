import { request } from "./request";
import type { BuildRecipeVersion, PipelineRevision } from "./buildTasks";

export interface RecipeGrant {
    id: string;
    recipeKey: string;
    version: number;
    targetId: string | null;
    sourceId: string;
    sourceRepository: string;
    targetRepository: string;
    actor: string;
    grantedAt: number;
}
export interface RecipeDirectory {
    versions: BuildRecipeVersion[];
    issued: RecipeGrant[];
    received: RecipeGrant[];
}
export interface RecipeReuse {
    grantId: string;
    packageInfo: string;
}
function path(project: string, grant = "") {
    return (
        "/api/admin/upstream/projects/" +
        encodeURIComponent(project) +
        "/workflow/recipe-grants" +
        (grant ? "/" + encodeURIComponent(grant) : "")
    );
}

export function recipeDirectory(project: string) {
    return request<RecipeDirectory>(path(project));
}

export function grantRecipe(
    project: string,
    version: BuildRecipeVersion,
    targetId: string | null,
) {
    return request<RecipeDirectory>(path(project), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            recipeKey: version.recipeKey,
            version: version.version,
            targetId,
            organization: targetId === null,
        }),
    });
}

export function revokeRecipe(project: string, grant: string) {
    return request<RecipeDirectory>(path(project, grant), { method: "DELETE" });
}

export function previewRecipe(project: string, grant: string) {
    return request<PipelineRevision>(path(project, grant));
}
