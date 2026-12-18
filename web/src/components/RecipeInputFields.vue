<script setup lang="ts">
const executable = defineModel<string>("executable", { required: true });
const parameters = defineModel<string>("parameters", { required: true });
const files = defineModel<string>("files", { required: true });
</script>
<template>
    <details>
        <summary>DSM 运行时和 Compose 参数（可选）</summary>
        <label
            >DSM 套件内的 Python、Node.js 或 Java 路径（留空时从镜像提取）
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
            >随包分发的挂载
            <textarea
                v-model="files"
                rows="2"
                placeholder="./config/defaults.json&#10;rw:./data"
            />
        </label>
        <small
            >每行一个公开路径。./config 为只读，rw:./data
            会把项目目录作为初始数据，优先迁移套件 var
            下的同名目录并保留原件。目录改名可填
            rw:./new=./old，优先读取同套件旧持久目录。不要选择含私密信息的目录。</small
        >
    </details>
</template>
