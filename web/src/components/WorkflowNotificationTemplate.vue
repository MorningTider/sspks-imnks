<script setup lang="ts">
import { nextTick, ref } from "vue";
import { workflowTemplateFields } from "../utils/workflowNotifications";

const template = defineModel<string>({ required: true });
const editor = ref<HTMLTextAreaElement>();

async function insert(event: Event) {
    const select = event.target as HTMLSelectElement;
    if (!editor.value || !select.value) return;
    const { selectionStart, selectionEnd, value } = editor.value;
    const placeholder = "{{" + select.value + "}}";
    select.value = "";
    const result =
        value.slice(0, selectionStart) +
        placeholder +
        value.slice(selectionEnd);
    if (result.length > 450) return;
    template.value = result;
    await nextTick();
    editor.value?.focus();
    editor.value?.setSelectionRange(
        selectionStart + placeholder.length,
        selectionStart + placeholder.length,
    );
}
</script>

<template>
    <label
        >消息模板
        <textarea
            ref="editor"
            v-model="template"
            rows="4"
            maxlength="450"
            required
        />
    </label>
    <label
        >插入系统字段
        <select aria-label="插入系统字段" @change="insert">
            <option value="">选择字段插入到光标位置</option>
            <option
                v-for="(label, field) in workflowTemplateFields"
                :key="field"
                :value="field"
            >
                {{ label }}
            </option>
        </select>
    </label>
</template>
