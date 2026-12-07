<script setup lang="ts">
import { computed } from "vue";

const info = defineModel<string>({ required: true });

function field(key: string) {
    const row = new RegExp(
        `^[ \\t]*${key}[ \\t]*=[^\\r\\n]*(?:\\r?\\n|$)`,
        "gm",
    );
    return computed({
        get() {
            const rows = info.value.match(row);
            const assignment = rows?.at(-1)?.trim() ?? "";
            const value = assignment.slice(assignment.indexOf("=") + 1).trim();
            if (value.startsWith('"') && value.endsWith('"')) {
                return value.slice(1, -1).replace(/\\([\\"$`])/g, "$1");
            }
            if (value.startsWith("'") && value.endsWith("'"))
                return value.slice(1, -1);
            return value;
        },
        set(value: string) {
            const base = info.value.replace(row, "").trimEnd();
            const escaped = value.replace(/[\\"$`]/g, "\\$&");
            const lines = [base, escaped ? `${key}="${escaped}"` : ""].filter(
                Boolean,
            );
            info.value = lines.length ? lines.join("\n") + "\n" : "";
        },
    });
}

const description = field("description");
const packageId = field("package");
const displayName = field("displayname");
const version = field("version");
const arch = field("arch");
const minimumDsm = field("os_min_ver");
const chineseDescription = field("description_chs");
const dependencies = field("install_dep_packages");
const port = field("adminport");
const protocol = field("adminprotocol");
const path = field("adminurl");
</script>

<template>
    <fieldset class="package-fields">
        <legend>DSM 套件中心信息</legend>
        <div class="launch-fields">
            <label
                >套件标识
                <input v-model.trim="packageId" required maxlength="128"
            /></label>
            <label
                >显示名称 <input v-model.trim="displayName" maxlength="128"
            /></label>
            <label
                >SPK 版本
                <input v-model.trim="version" required placeholder="例如 3.3.1"
            /></label>
            <label
                >架构
                <input
                    v-model.trim="arch"
                    required
                    placeholder="例如 geminilake"
            /></label>
            <label
                >最低 DSM 版本
                <input v-model.trim="minimumDsm" placeholder="例如 7.4-90080"
            /></label>
        </div>
        <label>
            简体中文简介
            <input v-model="chineseDescription" maxlength="2048" />
        </label>
        <label>
            默认简介
            <input v-model="description" maxlength="2048" />
            <small>留空时使用简体中文简介。</small>
        </label>
        <label>
            DSM 从属套件
            <input
                v-model="dependencies"
                maxlength="1024"
                placeholder="例如 Python3.14:ffmpeg8"
            />
            <small
                >填写实际依赖的 DSM 套件
                ID，用英文冒号分隔。随包提供的运行库可留空。</small
            >
        </label>
        <div class="launch-fields">
            <label>
                打开入口端口
                <input
                    v-model="port"
                    inputmode="numeric"
                    pattern="[0-9]{1,5}"
                    placeholder="例如 8080"
                />
            </label>
            <label>
                协议
                <select v-model="protocol">
                    <option value="">默认 HTTP</option>
                    <option value="http">HTTP</option>
                    <option value="https">HTTPS</option>
                </select>
            </label>
            <label>
                页面路径
                <input
                    v-model="path"
                    maxlength="512"
                    placeholder="例如 /login"
                />
            </label>
        </div>
        <small
            >端口填写应用在 NAS
            上实际对浏览器提供服务的端口。无需打开入口时可留空。</small
        >
    </fieldset>
</template>

<style scoped>
.package-fields {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.package-fields label {
    display: grid;
    gap: 6px;
    align-content: start;
}
.launch-fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 10rem), 1fr));
    gap: 12px;
}
</style>
