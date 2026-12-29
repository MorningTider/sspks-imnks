import { defineConfig } from "vite";
import { fileURLToPath } from "node:url";
import vue from "@vitejs/plugin-vue";

export default defineConfig({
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
