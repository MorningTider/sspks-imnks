# SSPKS-IMNKS

**SPK Workbench 1.3.0** · [Release notes](docs/releases/1.3.0.md) · [Follow-up plan](docs/development/v1-follow-up.md)

[简体中文](README.md) · [Documentation index](docs/README.md)

SSPKS is a self-hosted package repository and release workbench for Synology DSM 7. Track upstream versions, build applications, package and verify SPKs, review releases, and serve compatible versions to Package Center. The platform can also aggregate public third-party catalogs while leaving downloads on their original hosts.

These guides describe the current branch. Check the [release history](docs/releases/README.md) and the installed revision before upgrading.

## How a release runs

The platform reads upstream declarations, selects tools for the target architecture, and freezes inputs for a workflow run. Scheduling checks the queue and available resources. A host manager creates Worker processes as needed, then drains and removes surplus instances. Each Worker claims a task, renews its lease and returns evidence and artifacts. Verification, review and publication follow the project's workflow.

The Chinese technical guides cover the [system architecture](docs/development/architecture.md), [workflow nodes](docs/development/workflow-design.md), [scheduling](docs/development/scheduling-design.md), [Worker lifecycle](docs/development/worker-design.md), [network and catalog settings](docs/operations/network.md) and [development walkthrough](docs/development/engineering.md).

## Start locally

Use JDK 21, Maven, Node.js 22, npm, OpenSSL and curl. Run each block from the repository root in a separate terminal. The first terminal uses a temporary database and artifact directory. Keep the printed path to reuse the data during this trial.

```sh
cd server
export SPK_DEMO_DIR="$(mktemp -d)"
export DATABASE_URL="jdbc:sqlite:$SPK_DEMO_DIR/platform.db"
export SPK_STORAGE="$SPK_DEMO_DIR/artifacts"
printf '%s\n' "$SPK_DEMO_DIR"
export SPK_ADMIN_SETUP_TOKEN="$(openssl rand -hex 32)"
printf '%s\n' "$SPK_ADMIN_SETUP_TOKEN"
export SPK_PUBLIC_BASE_URL=http://127.0.0.1:8090
mvn spring-boot:run -Dspring-boot.run.arguments=--server.address=127.0.0.1
```

Keep the setup token printed below the path private. Start Vite in the second terminal.

```sh
cd web
npm ci
npm run dev
```

Open the URL printed by Vite, append `/#admin`, and register the first administrator using the setup token. Subsequent registrations create regular accounts. Check `curl -fsS http://127.0.0.1:8090/api/health` in a third terminal for `data.status` equal to `UP`. Stop the two processes with Ctrl+C. Temporary directories can be removed by the OS. Use persistent storage for real deployments.

The [server](server/) stores records in SQLite and packages on disk. The [web app](web/) serves the public catalog and the administration interface. [Compose](compose.yaml) bundles these two parts. For builds, configure a [Worker](worker/) or a [managed pool](docs/operations/resources.md#多主机多实例-worker) separately. A pool can create and retire processes as compatible jobs arrive or finish. Each instance handles one task at a time, subject to the global concurrency limit.

For a real NAS, set the public base URL to a reachable origin. Package Center queries `/repository` or the site root with the [provided HTTPS proxy](deploy/nginx/nginx-platform-https.conf). Static compatibility checks do not establish that the application starts on the target NAS.

## Deployment and checks

Preview a [deployment](deploy/README.md) from the repository root with `bash deploy/deploy.sh compose --dry-run`. Use `macos` or `systemd` to preview an upgrade of an existing host. Run `--check` for prerequisites or `--package NEW_DIRECTORY` to prepare a release without switching services. Omitting these options performs the deployment locally. See the [deployment guide](docs/operations/operations.md#统一部署入口) before running it.

Use `bash tools/check.sh docs` for the documentation checks and `bash tools/check.sh all` for the full local suite. See the [development guide](docs/development/README.md) for the required environment.

## Guides in Chinese

- [First run and verification](docs/getting-started/quickstart.md) · [Deploy and upgrade](docs/operations/operations.md)
- [Build and publish](docs/projects/usage.md) · [Node settings and schedules](docs/projects/configuration.md) · [Worker setup](docs/operations/worker.md)
- [Acceptance and device management](docs/verification/README.md) · [Build inputs and scheduling](docs/operations/resources.md)
- [DSM releases and retention](docs/platform/publishing.md) · [External sources](docs/platform/sources.md) · [Administration and integrations](docs/platform/administration.md)
- [Troubleshooting](docs/operations/troubleshooting.md) · [Engineering guidelines](AGENTS.md) · [Build and test](docs/development/architecture.md#构建和测试)
- [Platform architecture](docs/development/architecture.md) · [Workflow execution](docs/development/workflow-design.md) · [Scheduling and concurrency](docs/development/scheduling-design.md) · [Worker lifecycle and scaling](docs/development/worker-design.md)

See the [Spring Boot](examples/spring-boot/README.md) and [precompiled binary](examples/precompiled-binary/README.md) examples. Use the [repository script example](examples/repository-script/README.md) to check the Worker upload path with a [minimal fixture](examples/repository-script/.spk/build.sh).

Based on [jdel/sspks](https://github.com/jdel/sspks). The original PHP implementation is available in Git history. See [LICENSE](LICENSE).
