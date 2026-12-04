# SSPKS-IMNKS

English | [简体中文](README.md)

A self-hosted SPK repository and administration platform for Synology DSM 7. The platform uses Java, Vue, and SQLite. The verified hardware target is DS920+ running DSM 7.4-90080.

- [Local setup, deployment, and administration API](docs/operations.md)
- [Requirements and verification checklist](docs/feature-checklist.md)
- [Delivery and hardware verification records](docs/delivery-plan.md)

## Repository layout

- [server/](server/) contains the Spring Boot API, scheduling, and SQLite migrations.
- [web/](web/) contains the Vue catalog and administration UI.
- [worker/](worker/) fetches source, builds SPKs, and uploads artifacts.
- [deploy/](deploy/) contains Docker, systemd, Nginx, and deployment tooling.
- [docs/](docs/) contains requirements, architecture, deployment, and verification records.

[`.spk/build.sh`](.spk/build.sh) is a fixture for Worker compatibility with repository recipes.

The project originated from [jdel/sspks](https://github.com/jdel/sspks). The original PHP implementation is available through Git history. See [LICENSE](LICENSE).
