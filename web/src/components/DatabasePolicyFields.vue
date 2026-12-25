<script setup lang="ts">
import type { DatabaseCheck, DatabasePolicy } from "../api/buildTasks";

defineProps<{ restore?: boolean }>();
const database = defineModel<DatabasePolicy>();

function text(event: Event) {
    return (event.target as HTMLInputElement).value.trim();
}
function number(event: Event) {
    return text(event) ? Number(text(event)) : undefined;
}
function setEngine(event: Event) {
    const engine = text(event);
    const checks = database.value?.checks ?? [{ table: "" }];
    if (engine === "SQLITE") database.value = { engine, file: "", checks };
    else if (engine === "POSTGRESQL" || engine === "MYSQL")
        database.value = { engine, name: "", profile: "", checks };
    else database.value = undefined;
}
function edit(change: Partial<DatabasePolicy>) {
    if (database.value) database.value = { ...database.value, ...change };
}
function setCheck(index: number, change: Partial<DatabaseCheck>) {
    const checks = database.value?.checks.map((item, i) =>
        i === index ? { ...item, ...change } : item,
    );
    if (checks) edit({ checks });
}
function setKey(index: number, event: Event) {
    const keyColumn = text(event);
    setCheck(
        index,
        keyColumn
            ? { keyColumn }
            : {
                  keyColumn: undefined,
                  keyValue: undefined,
                  valueColumn: undefined,
              },
    );
}
function remove(index: number) {
    if (database.value)
        edit({ checks: database.value.checks.filter((_, i) => i !== index) });
}
function add() {
    if (database.value)
        edit({ checks: [...database.value.checks, { table: "" }] });
}
</script>

<template>
    <details :open="!!database">
        <summary>数据库一致性备份与数据检查</summary>
        <label
            >数据库类型
            <select :value="database?.engine ?? ''" @change="setEngine">
                <option value="">不启用</option>
                <option value="SQLITE">SQLite</option>
                <option value="POSTGRESQL">PostgreSQL</option>
                <option value="MYSQL">MySQL（InnoDB）</option>
            </select>
        </label>
        <template v-if="database">
            <label v-if="database.engine === 'SQLITE'"
                >数据库文件
                <input
                    required
                    maxlength="240"
                    :value="database.file"
                    placeholder="如 data/store.db"
                    @input="edit({ file: text($event) })"
                />
                <small
                    >相对于套件数据目录。请从文件快照中排除数据库及其日志。</small
                >
            </label>
            <template v-else>
                <label
                    >数据库名<input
                        required
                        maxlength="63"
                        :value="database.name"
                        @input="edit({ name: text($event) })"
                /></label>
                <label
                    >源连接配置名<input
                        required
                        maxlength="63"
                        :value="database.profile"
                        placeholder="如 origin"
                        @input="edit({ profile: text($event) })"
                /></label>
                <label v-if="restore"
                    >隔离恢复连接配置名<input
                        required
                        maxlength="63"
                        :value="database.restoreProfile"
                        placeholder="配置独立实例"
                        @input="edit({ restoreProfile: text($event) })"
                /></label>
                <small
                    >只填设备本地 etc/sspks-db/ 下的文件名，省略
                    .conf。请勿填写账号、密码或连接串。恢复需独立端口。</small
                >
            </template>
            <small
                >每次启动检查表和指定记录。升级时行数不得减少，指定列的摘要必须保持一致。检查失败保留备份。</small
            >
            <fieldset v-for="(item, index) in database.checks" :key="index">
                <legend>检查 {{ index + 1 }}</legend>
                <label
                    >表名<input
                        required
                        maxlength="63"
                        :value="item.table"
                        @input="setCheck(index, { table: text($event) })"
                /></label>
                <label
                    >最低行数<input
                        type="number"
                        min="0"
                        max="2147483647"
                        placeholder="0"
                        :value="item.minimumRows"
                        @input="
                            setCheck(index, { minimumRows: number($event) })
                        "
                /></label>
                <label
                    >唯一键列（可选）<input
                        maxlength="63"
                        :value="item.keyColumn"
                        placeholder="如 id"
                        @input="setKey(index, $event)"
                /></label>
                <template v-if="item.keyColumn">
                    <label
                        >数字键值<input
                            required
                            type="number"
                            min="0"
                            max="2147483647"
                            :value="item.keyValue"
                            @input="
                                setCheck(index, { keyValue: number($event) })
                            "
                    /></label>
                    <label
                        >比对内容的列（可选）<input
                            maxlength="63"
                            :value="item.valueColumn"
                            placeholder="留空只检查记录是否存在"
                            @input="
                                setCheck(index, {
                                    valueColumn: text($event) || undefined,
                                })
                            "
                    /></label>
                </template>
                <button
                    type="button"
                    class="secondary"
                    v-if="database.checks.length > 1"
                    @click="remove(index)"
                >
                    移除此项
                </button>
            </fieldset>
            <button
                type="button"
                class="secondary"
                :disabled="database.checks.length >= 16"
                @click="add"
            >
                添加检查
            </button>
        </template>
    </details>
</template>

<style scoped>
details,
fieldset,
label {
    min-width: 0;
}
details[open],
fieldset,
label {
    display: grid;
    gap: 8px;
}
fieldset {
    border: 1px solid #dce7e9;
    border-radius: 6px;
    margin: 0;
}
input,
select {
    min-width: 0;
    width: 100%;
    box-sizing: border-box;
}
small {
    color: #506979;
    line-height: 1.55;
}
button {
    justify-self: start;
}
summary {
    cursor: pointer;
    font-weight: 600;
}
</style>
