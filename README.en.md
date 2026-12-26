# SSPKS-IMNKS

**SPK Workbench 1.0.0** · [Release notes](docs/releases/1.0.0.md) · [Follow-up plan](docs/v1-follow-up.md)

[简体中文](README.md) · [Documentation index](docs/README.md)

SSPKS is a self-hosted package repository and release workbench for Synology DSM 7. Track upstream versions, build applications, package and verify SPKs, review releases, and serve compatible versions to Package Center. The platform can also aggregate public third-party catalogs while leaving downloads on their original hosts.

## Start locally

Use JDK 21, Maven, Node.js 22 and npm. Start both commands below from the repository root in separate terminals. Use a fresh development database for a first run.

```sh
cd server
export SPK_ADMIN_SETUP_TOKEN="$(openssl rand -hex 32)"
printf '%s\n' "$SPK_ADMIN_SETUP_TOKEN"
export SPK_PUBLIC_BASE_URL=http://127.0.0.1:8090
mvn spring-boot:run -Dspring-boot.run.arguments=--server.address=127.0.0.1
```

The command prints a one-time setup token. Keep it private. Register the first administrator at `/#admin` on the URL printed by Vite. Subsequent registrations create regular accounts.

```sh
cd web
npm ci
npm run dev
```

The [server](server/) stores records in SQLite and packages on disk. The [web app](web/) serves the public catalog and the administration interface. [Compose](compose.yaml) bundles these two parts. Configure a [Worker](worker/) separately for builds.

For a real NAS, set the public base URL to a reachable origin. Package Center queries `/repository` or the site root with the [provided HTTPS proxy](deploy/nginx-platform-https.conf). Static compatibility checks do not establish that the application starts on the target NAS.

## Guides in Chinese

- [First run and verification](docs/quickstart.md) · [Deploy and upgrade](docs/operations.md)
- [Build and publish](docs/spk-workflow/usage.md) · [Node settings and schedules](docs/spk-workflow/configuration.md) · [Worker setup](docs/spk-workflow/worker.md)
- [DSM releases and retention](docs/publishing.md) · [External sources](docs/sources.md) · [Administration and integrations](docs/administration.md)
- [Troubleshooting](docs/troubleshooting.md) · [Architecture and tests](docs/architecture.md)

See the [Spring Boot](examples/spring-boot/README.md) and [precompiled binary](examples/precompiled-binary/README.md) examples. The [.spk/build.sh](.spk/build.sh) fixture exercises the Worker upload path.

Based on [jdel/sspks](https://github.com/jdel/sspks). The original PHP implementation is available in Git history. See [LICENSE](LICENSE).
