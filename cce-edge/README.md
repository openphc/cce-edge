# cce-edge

One Spring Boot application that runs `cce-matcher-service`, `cce-step-sla-service` and `cce-protocol-service` as libraries, with no change to their code ([D-1](../docs/decisions.md)), and the audit converter, which takes ONIX's audit records over OTLP. The specification is [docs/cce-edge-service.md](../docs/cce-edge-service.md), and the converter's is [docs/beckn-cce-converter.md](../docs/beckn-cce-converter.md).

## Layout

```
cce-edge/
  settings.gradle   includeBuild of the four repositories under libs/
  build.gradle      depends on the three services and cce-common-util
  libs/             git submodules, pinned at release-2.1.0
    cce-common-util/
    cce-matcher-service/
    cce-step-sla-service/
    cce-protocol-service/
```

Each service already includes `../cce-common-util` in its own build, so the four sit side by side under `libs/`, and all of them use one `cce-common-util`. A build that depends on a service gets its plain jar. Nothing is published.

## Build

Needs JDK 21 (Gradle finds it as a toolchain), and git.

```
git clone --recurse-submodules <repository url>
cd cce-edge
./gradlew build
```

In a clone made without `--recurse-submodules`, fetch the four repositories first:

```
git submodule update --init
```

`./gradlew build` also runs `verifyPinnedLibraries`. It builds the four jars and fails if one is missing, is a boot jar, or holds no `org.openphc.cce` classes. It prints the jar each repository resolved to:

```
./gradlew verifyPinnedLibraries --rerun
./gradlew dependencies --configuration runtimeClasspath   # each one shows as "-> project ':<name>'"
```

The services' own tests run in their own repositories, not here. The edge's tests start PostgreSQL 16 in Docker, through Testcontainers, so Docker must be running.

## Running

The edge needs PostgreSQL and nothing else: no Kafka broker. It builds its schema in an empty database at start, from `src/main/resources/db/edge`. Configuration comes only from the environment. Five variables have no default, and the edge doesn't start without them:

- `DB_PASSWORD`;
- `CCE_EDGE_PARTICIPANT_ID`, the subscriber id of the facility the installation serves;
- `CCE_EDGE_ONIX_CALLER_URL`, the Sygnal caller module of the installation's ONIX, which the edge sends its Sygnal messages through;
- `CCE_EDGE_NETWORK_ID`, the network, whose registry lists the facilities the edge sends flags to, as `<namespace>/<registry>`;
- `CCE_EDGE_REGISTRY_URL`, the DeDi service that holds that registry, such as `https://fabric.nfh.global/registry/dedi`.

```
./gradlew bootJar
docker build -t cce-edge .
docker run -p 8090:8090 -p 4317:4317 -e DB_HOST=<host> -e DB_PASSWORD=<password> -e CCE_EDGE_PARTICIPANT_ID=<subscriber id> -e CCE_EDGE_ONIX_CALLER_URL=<ONIX Sygnal caller> -e CCE_EDGE_NETWORK_ID=<namespace>/<registry> -e CCE_EDGE_REGISTRY_URL=<DeDi service> cce-edge
```

`DB_PORT`, `DB_NAME` and `DB_USERNAME` default to `5432`, `ccedb` and `cce_user`. The other keys are in `src/main/resources/application.yml`. `GET /actuator/health` answers once the application has started.

Events come in from the installation's ONIX: its audit records, over OTLP gRPC on port 4317 (`CCE_EDGE_CONVERTER_OTLP_PORT`). The audit converter in the edge keeps the referral hand-offs of the served facility and hands each to the matcher in the same process ([docs/beckn-cce-converter.md](../docs/beckn-cce-converter.md)). The port has no TLS and no authentication, so only the installation's ONIX must be able to reach it. An export is answered once the matcher has taken its events. If the database stays unavailable, the export is answered `UNAVAILABLE` and ONIX sends it again. ONIX's export settings are in section 7 of that document.

## Moving the pin

The submodules follow each repository's `release-2.1.0` branch (`.gitmodules`), and each is pinned at one commit of it. To take later commits of that branch:

```
git submodule update --remote libs/cce-matcher-service   # or leave the path out for all four
./gradlew build
git add libs/cce-matcher-service
```

To move to another release, change `branch` for all four in `.gitmodules`, then do the same. Move all four together, because the services are built and released against one `cce-common-util`. The pull request names the old and new commits, so that a reviewer can read the services' changes between them.
