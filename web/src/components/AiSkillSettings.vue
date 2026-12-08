<script setup lang="ts">
import { confirmAdmin } from "../utils/adminConfirmation";
import { onMounted, ref } from "vue";
import {
    listAiSkills,
    saveAiSkill,
    deleteAiSkill,
    type AiSkill,
} from "../api/aiWorkspace";
import AdminFormDialog from "./AdminFormDialog.vue";

const skills = ref<AiSkill[]>([]);
const dialog = ref(false);
const busy = ref(false);
const editing = ref(false);
const builtIn = ref(false);
const name = ref("");
const instructions = ref("");
const error = ref("");

async function run(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "Skill 操作失败";
    } finally {
        busy.value = false;
    }
}
async function reload() {
    skills.value = (await listAiSkills()) ?? [];
}
function show(skill?: AiSkill) {
    editing.value = !!skill;
    builtIn.value = !!skill?.builtIn;
    name.value = skill?.name ?? "";
    instructions.value = skill?.instructions ?? "";
    error.value = "";
    dialog.value = true;
}
function save() {
    return run(async () => {
        if (
            !editing.value &&
            skills.value.some((item) => item.name === name.value)
        )
            throw new Error("Skill 名称已存在，请从列表编辑。");
        await saveAiSkill(name.value, instructions.value);
        await reload();
        dialog.value = false;
    });
}
async function remove(skill: AiSkill) {
    if (
        !(await confirmAdmin({
            title: "删除 Skill",
            message: `删除 Skill「${skill.name}」？`,
            confirmLabel: "删除 Skill",
        }))
    )
        return;
    return run(async () => {
        await deleteAiSkill(skill.name);
        await reload();
    });
}
onMounted(() => run(reload));
</script>

<template>
    <section class="card">
        <div class="section-head">
            <h2>Skill</h2>
            <button type="button" :disabled="busy" @click="show()">
                新增 Skill
            </button>
        </div>
        <p v-if="error && !dialog" class="error" role="alert">{{ error }}</p>
        <ul class="skill-list">
            <li v-for="skill in skills" :key="skill.name">
                <div>
                    <strong>{{ skill.name }}</strong>
                    <p>
                        {{
                            skill.builtIn
                                ? "平台内置 · 脚本和画布生成时使用"
                                : "生成时可选"
                        }}
                    </p>
                </div>
                <div class="action-row">
                    <button
                        type="button"
                        class="secondary"
                        @click="show(skill)"
                    >
                        {{ skill.builtIn ? "查看说明" : "编辑" }}
                    </button>
                    <button
                        v-if="!skill.builtIn"
                        type="button"
                        class="secondary danger"
                        :disabled="busy"
                        @click="remove(skill)"
                    >
                        删除
                    </button>
                </div>
            </li>
        </ul>
    </section>
    <AdminFormDialog
        v-model="dialog"
        :title="builtIn ? '流水线 Skill' : '补充 Skill'"
        wide
        :busy="busy"
    >
        <pre v-if="builtIn" class="skill-content">{{ instructions }}</pre>
        <form v-else class="skill-form" @submit.prevent="save">
            <label
                >Skill 名称
                <input
                    v-model.trim="name"
                    required
                    :readonly="editing"
                    pattern="[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}"
            /></label>
            <label
                >Markdown 说明
                <textarea
                    v-model="instructions"
                    rows="12"
                    maxlength="12000"
                    required
                />
            </label>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <button type="submit" :disabled="busy">保存 Skill</button>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.skill-list {
    list-style: none;
    padding: 0;
}
.skill-list li {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding: 12px 0;
    border-bottom: 1px solid var(--admin-border);
    overflow-wrap: anywhere;
}
.skill-list p {
    margin: 4px 0;
}
.skill-form,
.skill-form label {
    display: grid;
    gap: 10px;
}
.skill-form button {
    justify-self: start;
}
.skill-content {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    line-height: 1.65;
}
</style>
