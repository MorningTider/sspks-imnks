FROM node:22-bookworm-slim AS web
WORKDIR /build
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web/ ./
COPY worker/sspks/config/toolchains.json /worker/sspks/config/toolchains.json
COPY server/src/main/resources/compose-policy.json /server/src/main/resources/compose-policy.json
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS server
WORKDIR /build
COPY server/pom.xml ./
COPY server/src ./src
COPY worker/sspks/config/*.json /worker/sspks/config/
COPY deploy/tools/sspks_agent.py /deploy/tools/sspks_agent.py
COPY --from=web /build/dist ./src/main/resources/static
RUN mvn --batch-mode -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends git python3 \
    && rm -rf /var/lib/apt/lists/*
RUN mkdir -p /app/data && chown 10001:10001 /app/data
COPY deploy/tools/sspks_backup.py /app/sspks_backup.py
COPY --from=server /build/target/spk-platform-*.jar /app/platform.jar
COPY deploy/compose/acceptance.py /app/acceptance.py
COPY worker/sspks/config/ /app/tools/sspks/config/
COPY worker/sspks/acceptance/ /app/tools/sspks/acceptance/
USER 10001:10001
EXPOSE 8090
ENTRYPOINT ["python3", "-IB", "/app/acceptance.py"]
