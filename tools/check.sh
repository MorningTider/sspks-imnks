#!/usr/bin/env bash
# 仓库级检查入口。各模块仍然使用原生测试工具，失败立即停止。
set -euo pipefail
cd "$(dirname "$0")/.."

check_module() {
    printf '\n== %s ==\n' "$1"
    case "$1" in
        docs)
            python3 -B -m unittest discover -s tools/docs
            python3 -B tools/docs/check-links.py
            python3 -B tools/docs/roadmap-progress.py --check-local
            ;;
        flows)
            (cd worker && python3 -B -m unittest tests.test_dependency_routes tests.test_toolchain \
                tests.test_build_worker.DependencyReportsTest tests.test_acceptance_platform \
                tests.test_git_acquire.GitAcquisitionTest.test_single_component_repository \
                tests.test_application_upgrade tests.test_upgrade_contract \
                tests.test_auto_dependencies.AutoDependenciesTest.test_python_requirements_lock_precedes_stale_text_and_does_not_silently_fall_back \
                tests.test_auto_dependencies.AutoDependenciesTest.test_python_wheels_match_abi_and_target_architecture)
            (cd web && node --test tests/{dependencySources,deviceApproval,managedRules,toolchains,upstreamMonitors,containerRecipes,workflowResources,buildLog,repositoryRetention}.test.mjs)
            (cd server && mvn -Dtest=AutomaticToolchainFlowTest,ToolchainCatalogTest,ToolchainCacheTest,ProjectEnvironmentTest,BuildProjectTestsTest,ForgeReleasesTest,GithubUpstreamVersionServiceTest,ToolDeclarationsTest,BuildLocationTest,WorkflowChangelogsTest,WorkflowBuildsTest,WorkflowAcceptanceTest,SpkRuntimeTargetTest,VerificationApiTest,DependencySourcesApiTest,NetworkRoutesTest,DsmPublishingFlowTest test)
            ;;
        web)
            (cd web && npm run typecheck && npm test && npm run format:check && npm run build)
            ;;
        server) (cd server && mvn verify) ;;
        worker)
            python3 -IB worker/sspks_acceptance.py --help >/dev/null
            python3 -IB worker/build-worker.py --help >/dev/null
            python3 -IB tools/test_verify_workflows.py
            python3 -B -m unittest discover -s worker
            ;;
        deploy)
            bash -n deploy/deploy.sh
            bash -n examples/precompiled-binary/stage.sh
            sh -n examples/repository-script/.spk/build.sh
            python3 -B -m unittest discover -s deploy
            ;;
        *) printf '未知检查项 %s。请运行 bash tools/check.sh --help\n' "$1" >&2; exit 2 ;;
    esac
}

case "${1:-all}" in
    -h|--help)
        echo "用法  bash tools/check.sh [all | flows | docs web server worker deploy]"
        echo "flows 快速检查跨模块业务，all 包含其全部用例。可指定多个模块。先在 web 运行 npm ci。可选集成测试需要另行准备 Docker 镜像和工具。"
        exit 0 ;;
    all) [[ $# -le 1 ]] || exit 2; set -- docs worker deploy web server ;;
esac
for module in "$@"; do check_module "$module"; done
