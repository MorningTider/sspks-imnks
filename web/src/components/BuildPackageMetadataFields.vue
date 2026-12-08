<script setup lang="ts">
import { computed } from "vue";

const info = defineModel<string>({ required: true });
const props = defineProps<{ compact?: boolean }>();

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
    <fieldset
        class="package-fields"
        :class="{ compact: props.compact }"
        aria-label="DSM 套件中心信息"
    >
        <legend v-if="!props.compact">DSM 套件中心信息</legend>
        <label>
            套件 ID
            <input v-model.trim="packageId" required maxlength="128" />
        </label>
        <label>
            SPK 版本
            <input v-model.trim="version" required placeholder="例如 3.3.1" />
        </label>
        <div class="launch-fields">
            <label>
                目标架构
                <input
                    v-model.trim="arch"
                    required
                    placeholder="例如 geminilake"
                />
            </label>
            <label>
                最低 DSM 版本
                <input v-model.trim="minimumDsm" placeholder="例如 7.4-90080" />
            </label>
        </div>
        <label>
            从属套件
            <input
                v-model="dependencies"
                maxlength="1024"
                placeholder="例如 Python3.14:ffmpeg8"
            />
            <small v-if="!props.compact">用英文冒号分隔 DSM 套件 ID。</small>
        </label>
        <details :open="!props.compact">
            <summary>显示信息与打开入口</summary>
            <div class="package-fields-details">
                <label>
                    显示名称
                    <input v-model.trim="displayName" maxlength="128" />
                </label>
                <label>
                    简体中文简介
                    <input v-model="chineseDescription" maxlength="2048" />
                </label>
                <label>
                    默认简介
                    <input v-model="description" maxlength="2048" />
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
            </div>
        </details>
    </fieldset>
</template>

<style scoped>
.package-fields {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.package-fields.compact {
    margin: 0;
    padding: 0;
    border: 0;
}
.package-fields-details {
    display: grid;
    gap: 12px;
    margin-block-start: 12px;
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
