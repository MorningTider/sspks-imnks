<script setup lang="ts">
const executable = defineModel<string>("executable", { required: true });
const parameters = defineModel<string>("parameters", { required: true });
const files = defineModel<string>("files", { required: true });
</script>
<template>
    <details>
        <summary>DSM 运行时和 Compose 参数（可选）</summary>
        <label
            >DSM 套件内的 Python、Node.js 或 Java 路径
            <input
                v-model.trim="executable"
                placeholder="/var/packages/套件标识/target/bin/python3"
            />
        </label>
        <label
            >Compose 公开参数
            <textarea
                v-model="parameters"
                rows="2"
                placeholder="PORT=8080&#10;MODE=production"
            />
        </label>
        <small>每行一个。参数会写入配方并随应用分发，请勿填写凭证。</small>
        <label
            >随包分发的只读挂载
            <textarea
                v-model="files"
                rows="2"
                placeholder="./config/defaults.json"
            />
        </label>
        <small
            >只选可公开的项目文件或目录，每行一个。其余相对挂载只接受空目录并转为命名卷。</small
        >
    </details>
</template>
