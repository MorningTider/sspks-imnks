import { defineConfig } from "vite";
import { fileURLToPath } from "node:url";
import vue from "@vitejs/plugin-vue";

import { readFileSync, readdirSync } from "node:fs";
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";

function sourceDigest() {
    const root = fileURLToPath(new URL("./", import.meta.url));
    const sources = readdirSync(root + "src", {
        recursive: true,
        withFileTypes: true,
    })
        .filter((e) => e.isFile())
        .map((e) => (e.parentPath ?? e.path).slice(root.length) + "/" + e.name);
    const hash = createHash("sha256");
    for (const file of [
        ...sources,
        "package.json",
        "package-lock.json",
        "vite.config.js",
        "index.html",
    ].sort()) {
        hash.update(file + "\0");
        hash.update(
            createHash("sha256")
                .update(readFileSync(root + file))
                .digest(),
        );
    }
    return hash.digest("hex");
}

function revision() {
    try {
        return execFileSync("git", ["rev-parse", "--verify", "HEAD"], {
            encoding: "utf8",
            stdio: ["ignore", "pipe", "ignore"],
        }).trim();
    } catch {
        return "";
    }
}

export default defineConfig({
    define: {
        __SPK_SOURCE__: JSON.stringify(sourceDigest()),
        __SPK_REVISION__: JSON.stringify(revision()),
    },
    plugins: [vue()],
    server: {
        fs: {
            allow: [
                fileURLToPath(new URL("./", import.meta.url)),
                fileURLToPath(
                    new URL(
                        "../server/src/main/resources/compose-policy.json",
                        import.meta.url,
                    ),
                ),
                fileURLToPath(
                    new URL(
                        "../worker/sspks/config/toolchains.json",
                        import.meta.url,
                    ),
                ),
            ],
        },
        proxy: {
            "/api": "http://127.0.0.1:8090",
            "/repository": "http://127.0.0.1:8090",
            "/downloads": "http://127.0.0.1:8090",
        },
    },
});
