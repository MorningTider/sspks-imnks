<script setup lang="ts">
defineProps<{ required?: boolean }>();
const pattern = defineModel<string>({ required: true });
</script>

<template>
    <label>
        SPK 附件匹配规则{{ required ? "" : "（可选）" }}
        <input
            v-model.trim="pattern"
            :required="required"
            maxlength="128"
            placeholder="例如 -x86_64.spk 或 app_{version}_x86_64.spk"
        />
        <small>
            可填文件名后缀，或含 <code>{version}</code> 的完整文件名。
            <code>{version}</code> 使用去掉标签前缀后的数字版本。
        </small>
    </label>
</template>
