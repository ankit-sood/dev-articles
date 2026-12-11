# Postgres Observability in Spring Boot: Pool, Query and Server Metrics



*Part 2. In [part 1](#) we exposed MongoDB client-side metrics through Micrometer and Prometheus. Same idea, different database: here's what you get for Postgres, what you don't, and how to fill the gaps.*

---

## The difference from Mongo

The MongoDB driver has built-in hooks (command listeners and pool listeners) that Micrometer plugs into. The PostgreSQL JDBC driver has nothing comparable.

You still get the same visibility, but from three layers:

| Layer | Answers | Effort |
|---|---|---|
| 1. Connection pool (HikariCP) | "Are we running out of connections?" | Free |
| 2. Query level | "Which query or repository method is slow?" | One dependency or property |
| 3. Server side | "How is the database itself doing?" | Run an exporter and an extension |

If you read part 1, the Prometheus and Actuator setup is identical. Here's the short version, so this post stands alone.

> Everything here was run against the same small sample app as part 1 (Spring Boot 3.5.16, Micrometer 1.15), this time against a **real embedded Postgres** and the real Hikari pool. Code: `[link to repo]`. Laptop latencies aren't production numbers; metric names, tags and behaviour are what matter.

---

## Step 0: Actuator and Prometheus (recap)

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
    <scope>runtime</scope>
</dependency>
```

```properties
management.endpoints.web.exposure.include=health,info,prometheus,metrics
```

Check `http://localhost:8080/actuator/prometheus`. If you see metrics, move on.

---

## Layer 1: Connection pool metrics (free)

Spring Boot uses HikariCP by default, and it binds Hikari's metrics to Micrometer automatically. You write no code and add no listeners.

Open `/actuator/metrics` and look for `hikaricp.*`:

| Metric | Meaning | Mongo equivalent |
|---|---|---|
| `hikaricp.connections` | Total connections in the pool | `pool.size` |
| `hikaricp.connections.active` | Connections in use | `pool.checkedout` |
| `hikaricp.connections.idle` | Connections sitting idle | n/a |
| `hikaricp.connections.pending` | Threads waiting for a connection | `pool.waitqueuesize` |
| `hikaricp.connections.acquire` | Time spent waiting to get a connection | n/a |
| `hikaricp.connections.usage` | Time a connection was held before being returned | n/a |
| `hikaricp.connections.timeout` | Count of failed acquisitions | n/a |
| `hikaricp.connections.max` / `.min` | Configured pool bounds | n/a |

In Prometheus format, they look like this:

```prometheus
hikaricp_connections_active{pool="HikariPool-1"} 3.0
hikaricp_connections_pending{pool="HikariPool-1"} 0.0
hikaricp_connections_acquire_seconds_count{pool="HikariPool-1"} 1523.0
hikaricp_connections_acquire_seconds_sum{pool="HikariPool-1"} 0.84
```

### Name your pool

If you run more than one DataSource, or just want readable graphs:

```properties
spring.datasource.hikari.pool-name=orders-db
spring.datasource.hikari.maximum-pool-size=10
spring.datasource.hikari.connection-timeout=2000
```

### The alerts that matter

**Anyone waiting for a connection** (should be zero almost all the time):

```promql
max_over_time(hikaricp_connections_pending[5m]) > 0
```

**Pool saturation:**

```promql
hikaricp_connections_active / hikaricp_connections_max
```

**Average time to get a connection:**

```promql
rate(hikaricp_connections_acquire_seconds_sum[5m])
/
rate(hikaricp_connections_acquire_seconds_count[5m])
```

**Connection acquisition timeouts:**

```promql
increase(hikaricp_connections_timeout_total[5m]) > 0
```

Two of these show the classic "Connection is not available, request timed out after 30000ms" failure before users report it.

> **A pool-size trap:** `usage` time is where connection leaks and "holding a connection during a slow HTTP call" bugs show up. If usage is long and acquire is climbing, the fix is rarely a bigger pool.

### What exhaustion looks like

To see these metrics move, I set the sample app's pool to 5 connections with a 2-second timeout, then fired 8 concurrent requests that each hold a connection for 3 seconds:

```plaintext
while running:  active=5  idle=0  pending=3  timeout_total=0
caller 5 -> HTTP 500 in 2.03s
caller 7 -> HTTP 500 in 2.03s
caller 8 -> HTTP 500 in 2.04s
the other 5 callers -> HTTP 200 in ~3.0s
afterwards:     active=0  idle=5  pending=0  timeout_total=3
```

And the application log, for the three that failed:

```plaintext
Connection is not available, request timed out after 2004ms (total=5, active=5, idle=0, waiting=0)
```

That's the whole story in two gauges and one counter: `active == max` with `pending > 0` means demand exceeds the pool right now, and `timeout_total` going up means requests have already failed because of it. From the outside this looks like "Postgres is slow". From the pool's point of view Postgres was busy serving five long queries and the other three callers never got a connection.

---

## Layer 2: Query-level metrics

This is the gap versus Mongo. Pool metrics tell you that you're slow. They don't tell you which query is slow. You have a few options, from coarse to fine.

### Option A: Spring Data repository metrics

If you use Spring Data, Boot times every repository method invocation. The metric is `spring.data.repository.invocations`, and I saw it without configuring anything:

```prometheus
spring_data_repository_invocations_seconds_count{repository="AuthorRepository",method="findAllWithBooks",state="SUCCESS",exception="None"} 1
```

You'll see which repository method is slow, tagged by repository, method, state and exception. It costs nothing, but you see methods, not SQL.

### Option B: Hibernate statistics (if you use JPA)

Turning the property on is **not enough on its own**. Spring Boot's Hibernate metrics support is switched on only when `org.hibernate.stat.HibernateMetrics` is on the classpath, and that class lives in a separate artifact the JPA starter doesn't include. With just the property, I got zero `hibernate.*` metrics. You need both the dependency (Boot manages the version) and the property:

```xml
<dependency>
    <groupId>org.hibernate.orm</groupId>
    <artifactId>hibernate-micrometer</artifactId>
</dependency>
```

```properties
spring.jpa.properties.hibernate.generate_statistics=true
```

With both, Micrometer exposes 28 `hibernate.*` metrics such as query executions, entity loads, collection fetches, prepared statements and cache hit/miss counts. No custom binder is needed.

Statistics add some overhead, so use them deliberately. They're great in test environments for catching N+1 queries.

**Catching an N+1.** I tried this on 50 authors with 3 books each, computing the same answer two ways: one request loops over lazy collections (N+1), the other uses a single `join fetch`. The change in each metric across one request:

| Metric | N+1 | Join fetch |
|---|---|---|
| `hibernate.collections.fetches` | **+50** | +0 |
| `hibernate.statements{status="prepared"}` | **+51** | +1 |
| `hibernate.query.executions` | +1 | +1 |

Look at the last row. `hibernate.query.executions` counts HQL/JPQL queries, and lazy collection loads aren't HQL queries, so it's 1 either way and would never flag an N+1. Watch `collections.fetches` and the prepared-statement count instead. A handy dashboard number is statements per HTTP request: a sudden jump after a deploy, from a handful to dozens, is an N+1 with a timestamp.

Two small things: `hibernate.statements` carries a `status` tag (`prepared` and `closed`), so filter on `prepared` or you'll mix two different counts. And statistics make Hibernate log a multi-line "Session Metrics" block for every session; quiet it with `logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN`.

### Option C: JDBC-level observations with `datasource-micrometer`

This is the closest equivalent to Mongo's `MongoMetricsCommandListener`. The library wraps your `DataSource` and emits Micrometer observations for queries, connections and result sets.

```xml
<dependency>
    <groupId>net.ttddyy.observation</groupId>
    <artifactId>datasource-micrometer-spring-boot</artifactId>
    <version>1.5.1</version> <!-- 1.x targets Spring Boot 3, 2.x targets Spring Boot 4 -->
</dependency>
```

I ran version 1.5.1 on Spring Boot 3.5.16. It produces `jdbc.query`, `jdbc.connection` and `jdbc.result-set` timers, plus active/idle/max/min gauges for connections:

```prometheus
jdbc_query_seconds_count{error="none",jdbc_datasource_driver="org.postgresql.Driver",jdbc_datasource_name="orders-db",jdbc_datasource_pool="orders-db"} 275
jdbc_query_seconds_max{...same tags...} 3.002
```

Because it works at the JDBC layer, it also works with plain `JdbcTemplate`, jOOQ or MyBatis. It isn't tied to JPA. (In the sample app the 3.002s max is a `pg_sleep(3)` issued through a plain `JdbcTemplate`, which is a nice check that the timer sees what you think it sees.)

**Watch your cardinality.** Tagging metrics with raw SQL text can explode your time series. Out of the box this library doesn't do that: the only tags I saw were the driver, the datasource name, the pool and `error`, and a test in the sample app asserts that no SQL text is a tag. The flip side is that `jdbc.query` tells you *that* queries got slower, not *which* one. Pair it with repository metrics (Option A) or `pg_stat_statements` (Layer 3) to find the culprit.

### Option D: p6spy

p6spy intercepts JDBC calls and logs the SQL with timings. It's better for debugging the exact statement than for dashboards. Use it for investigation, and use the options above for monitoring.

### Which one?

| You want | Pick |
|---|---|
| Free and coarse | A (repository metrics) |
| N+1 detection in JPA apps | B (Hibernate statistics) |
| Per-query timing (aggregated, not per distinct SQL), any data access library | C (`datasource-micrometer`) |
| "Show me the actual SQL right now" | D (p6spy) |

---

## Layer 3: The database's own view

Client metrics tell you how your app experiences Postgres. The server knows things the client can't, such as locks, replication lag and who else is hammering it.

### `pg_stat_statements`: find the expensive queries

This extension tracks every distinct query across all clients. It is the single best tool for "which query is the problem".

In `postgresql.conf`:

```conf
shared_preload_libraries = 'pg_stat_statements'
```

Restart, then:

```sql
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

SELECT query, calls, total_exec_time, mean_exec_time, rows
FROM pg_stat_statements
ORDER BY total_exec_time DESC
LIMIT 10;
```

(On Postgres 12 and older, the columns are `total_time` and `mean_time`.)

### `postgres_exporter`: server metrics into Prometheus

```bash
docker run -d -p 9187:9187 \
  -e DATA_SOURCE_NAME="postgresql://user:pass@host:5432/dbname?sslmode=disable" \
  quay.io/prometheuscommunity/postgres-exporter
```

Add it as a scrape target:

```yaml
scrape_configs:
  - job_name: 'postgres'
    static_configs:
      - targets: ['localhost:9187']
```

You get connection counts, transaction rates, cache hit ratios, lock info and more. Start with `pg_up` and `pg_stat_activity_count`.

### Managed Postgres

If your database is a managed cloud service, check its built-in metrics and slow-query tooling first. They often cover what the exporter would.

---

## Putting it together

When the 3 a.m. page comes, the three layers narrow it down fast:

| Symptom | Where to look |
|---|---|
| `hikaricp_connections_pending > 0` | Layer 1. Pool exhausted. Look at `usage` time for leaks or slow holders |
| Pool is healthy, but one endpoint is slow | Layer 2. Find the repository method or statement |
| App-side queries look fine, but everything is slow | Layer 3. Server load, locks, a rogue query from another service |
| Queries slow only at certain hours | Layer 3. Check `pg_stat_statements` and long-running transactions |

---

## Mongo vs Postgres: the cheat sheet

| | MongoDB | PostgreSQL |
|---|---|---|
| Pool metrics | Add `MongoMetricsConnectionPoolListener` if you build your own client | Automatic with HikariCP |
| Query timing | `MongoMetricsCommandListener` | Repository metrics, Hibernate stats or `datasource-micrometer` |
| Server-side | Provider tooling | `postgres_exporter` and `pg_stat_statements` |
| Surprise factor | Custom client silently drops metrics | Pool is easy, query-level is opt-in |

---

## Wrapping up

1. **Pool metrics are free.** Name your pool and alert on `pending` and `acquire` time.
2. **Query-level visibility is opt-in.** Start with repository metrics, add `datasource-micrometer` when you need JDBC-level query timing, and `hibernate-micrometer` when you want to catch N+1.
3. **Don't skip the server side.** `pg_stat_statements` finds the query that no client-side graph will ever point at.

*If this helped, a clap or a follow goes a long way.*

---

