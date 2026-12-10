# db-observability-demo

Client-side Postgres and Mongo metrics with Spring Boot 3.5, Micrometer and Prometheus.
Companion code for the two articles in [`../articles`](../articles).

No Docker, no installs, no Prometheus server: Postgres is a real embedded Postgres
([Zonky](https://github.com/zonkyio/embedded-postgres)) and Mongo is an in-memory server that
speaks the real wire protocol ([mongo-java-server](https://github.com/bwaldvel/mongo-java-server)),
so the real JDBC/Mongo drivers and the real Hikari pool are exercised.

## Run it

```bash
mvn spring-boot:run                      # http://localhost:8089 (server.port in application.properties)
curl localhost:8089/actuator/prometheus  # what Prometheus would scrape
mvn test                                 # 9 tests; every claim in the articles is asserted here
```

Requires Java 21+ and Maven. All settings live in `src/main/resources/application.properties`
(pool size, `generate_statistics`, the Mongo case switches). The `remote` profile adds `application-remote.properties`.

**On JDK 23+** the embedded Mongo emulator's Netty triggers a harmless `sun.misc.Unsafe` deprecation warning.
The pom silences it automatically for `mvn spring-boot:run` and `mvn test` (profile `jdk23plus`).
If you launch from an IDE, add `--sun-misc-unsafe-memory-access=allow` to the VM options (JDK 23+ only;
older JVMs refuse to start with that flag).

| Endpoint | What it shows |
|---|---|
| `GET /api/postgres/authors/n-plus-one` | 51 statements, `hibernate.collections.fetches` +50 |
| `GET /api/postgres/authors/join-fetch` | 1 statement, `hibernate.collections.fetches` +0 |
| `GET /api/postgres/pool/hold?ms=3000` | holds a pooled connection (see `scripts/pool-exhaustion.sh`) |
| `POST /api/mongo/events?type=click` | a Mongo `insert` |
| `GET /api/mongo/events?type=click` | a Mongo `find` |
| `GET /api/mongo/fail` | a Mongo command that fails, so you can see `status="FAILED"` |

## The two Mongo cases

```bash
# Case A (default): Spring Boot builds the MongoClient -> metrics for free
mvn spring-boot:run

# Case B: you build the MongoClient yourself
mvn spring-boot:run -Dspring-boot.run.arguments="--demo.mongo.custom-client=true --demo.mongo.listeners=true"   # metrics
mvn spring-boot:run -Dspring-boot.run.arguments="--demo.mongo.custom-client=true --demo.mongo.listeners=false"  # app works, ZERO mongodb.* metrics
```

## Pool exhaustion

```bash
mvn spring-boot:run &            # pool = 5, connection-timeout = 2s
BASE=localhost:8089 scripts/pool-exhaustion.sh
```

## Point it at real databases

```bash
POSTGRES_URL=jdbc:postgresql://host:5432/db POSTGRES_USER=... POSTGRES_PASSWORD=... \
MONGODB_URI=mongodb://host:27017 \
mvn spring-boot:run -Dspring-boot.run.profiles=remote
```

The `remote` profile uses `ddl-auto: update` (it creates `author` and `book` tables) and does not seed data
unless you set `DEMO_SEED=true`. Use a scratch database.

## Versions

Spring Boot 3.5.16, Micrometer 1.15, `datasource-micrometer` 1.5.1 (the 1.x line targets Boot 3,
2.x targets Boot 4), `hibernate-micrometer` (managed by Boot).
