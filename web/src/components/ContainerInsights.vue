<script setup lang="ts">
import type { ContainerInsight } from "../utils/containerRecipes";
defineProps<{ items: ContainerInsight[] }>();
</script>
<template>
    <div v-if="items.length" class="container-insights">
        <details
            v-for="item in items"
            :key="item.file + ':' + item.service"
            :open="items.length < 4"
        >
            <summary>
                {{ item.file }} {{ item.service ? " · " + item.service : "" }}
            </summary>
            <dl>
                <template v-if="item.image"
                    ><dt>{{ item.service ? "镜像" : "最终基础镜像" }}</dt>
                    <dd>{{ item.image }}</dd></template
                >
                <template v-if="item.context && item.service"
                    ><dt>构建</dt>
                    <dd>
                        {{ item.context }} · {{ item.dockerfile }}
                    </dd></template
                >
                <template v-if="item.buildArguments?.length">
                    <dt>构建参数名</dt>
                    <dd>{{ item.buildArguments.join("、") }}</dd>
                </template>
                <template v-if="item.dataMounts?.length">
                    <dt>相对挂载</dt>
                    <dd>{{ item.dataMounts.join("、") }}</dd>
                </template>
                <template v-if="item.nativeLaunch">
                    <dt>原生工作目录</dt>
                    <dd>{{ item.nativeLaunch.directory }}</dd>
                    <dt>运行入口</dt>
                    <dd>
                        {{ item.nativeLaunch.runtime }} ·
                        {{ item.nativeLaunch.program }}
                    </dd>
                </template>
                <template v-if="item.target"
                    ><dt>{{ item.service ? "构建阶段" : "候选导出阶段" }}</dt>
                    <dd>{{ item.target }}</dd></template
                >
                <template v-if="item.executable"
                    ><dt>入口</dt>
                    <dd>{{ item.executable }}</dd></template
                >
                <template v-if="item.ports.length"
                    ><dt>端口</dt>
                    <dd>{{ item.ports.join("、") }}</dd></template
                >
                <template v-if="item.variables.length"
                    ><dt>变量名</dt>
                    <dd>{{ item.variables.join("、") }}</dd></template
                >
                <template v-if="item.volumes.length"
                    ><dt>卷目标</dt>
                    <dd>{{ item.volumes.join("、") }}</dd></template
                >
                <template v-if="item.dependencies.length"
                    ><dt>依赖服务</dt>
                    <dd>{{ item.dependencies.join("、") }}</dd></template
                >
            </dl>
            <small v-for="note in item.checks" :key="note">{{ note }}</small>
        </details>
    </div>
</template>
<style scoped>
.container-insights {
    display: grid;
    gap: 8px;
    min-width: 0;
    overflow-wrap: anywhere;
}
details {
    padding: 10px;
    border: 1px solid #cbdfe0;
    border-radius: 6px;
}
dl {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    gap: 4px 12px;
    margin: 8px 0;
    font-size: 0.9rem;
}
dt {
    color: #516875;
}
dd {
    margin: 0;
}
small {
    display: block;
}
</style>
