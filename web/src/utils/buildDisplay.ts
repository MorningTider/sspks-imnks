import type { BuildState } from "../api/buildTasks";

export const buildStates: Record<BuildState, string> = {
    QUEUED: "排队中",
    RUNNING: "构建中",
    CANCELLING: "正在取消",
    SUCCEEDED: "成功",
    FAILED: "失败",
    TIMED_OUT: "超时",
    CANCELLED: "已取消",
    OUTPUT_DELETED: "产物已删除",
};
const failureStages: Record<string, string> = {
    claimed: "领取任务",
    "source-transient": "源码传输中断或超时",
    "source-auth": "源码访问授权失败",
    "fetch-source": "拉取源码",
    "prepare-workspace": "准备独立工作区",
    "prepare-toolchain": "准备并核验工具链",
    "check-image": "检查构建镜像",
    "prepare-icon": "准备 SPK 图标",
    "render-icon": "从构建产物生成 SPK 图标",
    "build-spk": "执行构建",
    "assemble-spk": "组装 SPK",
    "validate-spk": "静态校验 SPK",
    "read-recipe-digest": "读取配方摘要",
    "prepare-archive": "读取应用归档",
    "archive-application": "归档应用产物",
    "upload-archive": "保存应用归档",
    "upload-spk": "上传套件",
    "report-script": "回传脚本结果",
};

export function phaseLabel(stage: string) {
    const step = /^custom-stage-(\d+)$/.exec(stage);
    return step ? `构建步骤 ${step[1]}` : (failureStages[stage] ?? stage);
}
