*Server dashboards tell you how the database feels. Client-side metrics tell you how your app feels talking to it. Those are not always the same story.*

---

## The 3 am mystery

Your API latency spikes. You check the database dashboard: CPU is fine, no throttling, nothing on fire. You check the app: no exceptions, just... **slow**.

Then someone finds this in the logs:

```plaintext
com.mongodb.MongoTimeoutException:
Timed out after 120000 ms while waiting for a connection to server db-host:27017.
```

(The number is your pool's `maxWaitTime`; the driver default is 120000 ms. Older drivers also threw a `MongoWaitQueueFullException`, but the 5.x driver doesn't have that class.)

The database was fine. Your **connection pool** was exhausted. And you had no graph for it.

Server side metrics can't see this. Only the **client** knows how long it waited for a connection, how many connections are checked out, and how long each command took from the app's point of view (network included).

This post shows how to expose those metrics in a Spring Boot app using **Micrometer** and **Prometheus**. It takes about 15 minutes, and it needs only two listener classes you probably already have on your classpath.

> Everything here was run against a small sample app (Spring Boot 3.5.16, Micrometer 1.15, Mongo Java driver 5.5). Code: [Link to repo](https://github.com/ankit-sood/dev-articles/tree/main/db-observability-demo). The sample talks to an in-memory server that speaks the real Mongo wire protocol, so the real driver and the real listeners run. Metric names, tags and behaviour are real; latencies are not representative of a cluster.

---

## What we'll build

By the end you'll have:

1. A Spring Boot app exposing `/actuator/prometheus`
2. MongoDB driver metrics flowing into it:
    - `mongodb.driver.commands`: per-command latency and counts
    - `mongodb.driver.pool.size`: connections in the pool
    - `mongodb.driver.pool.checkedout`: connections currently in use
    - `mongodb.driver.pool.waitqueuesize`: threads waiting for a connection
    - `mongodb.driver.pool.checkoutfailed`: checkouts that gave up waiting
3. A Prometheus scrape config and a few queries worth alerting on

---

## Step 1: Set up Prometheus in Spring Boot

If your app already serves `/actuator/prometheus`, skip to Step 2.

### Add the dependencies

Maven:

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

Gradle:

```groovy
implementation 'org.springframework.boot:spring-boot-starter-actuator'
runtimeOnly 'io.micrometer:micrometer-registry-prometheus'
```

You don't need to set a version. Spring Boot's dependency management picks a compatible one.

Actuator pulls in Micrometer core, which contains the MongoDB binders we'll use in a minute. The Prometheus registry formats the metrics so Prometheus can scrape them.

### Expose the endpoints

Actuator hides most endpoints by default. In `application.properties`:

```properties
management.endpoints.web.exposure.include=health,info,prometheus,metrics
```

Or the YAML version:

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,prometheus,metrics
```

### Verify it

Start the app and hit:

```bash
curl http://localhost:8080/actuator/prometheus | head -20
```

You should see text like:

```prometheus
# HELP jvm_memory_used_bytes The amount of used memory
# TYPE jvm_memory_used_bytes gauge
jvm_memory_used_bytes{area="heap",id="G1 Eden Space",} 2.6214400E7
...
```

If you see that, Prometheus support is working.

> **Security note:** `/actuator/prometheus` can leak internal details. In production, put it on a separate management port (`management.server.port=9090`) or behind your network or auth layer. Don't expose it to the internet.

### Point Prometheus at it

In `prometheus.yml`:

```yaml
scrape_configs:
  - job_name: 'my-spring-app'
    metrics_path: '/actuator/prometheus'
    scrape_interval: 15s
    static_configs:
      - targets: ['localhost:8080']
```

On Kubernetes you'd typically use pod annotations or a `ServiceMonitor` instead of `static_configs`, but the metrics path is the same.

---

## Step 2: Get the MongoDB metrics

There are two cases. Which one you're in depends on how your Mongo client is created.

### Case A: you use Spring Boot's auto-configured client

You may already have the metrics. Spring Boot registers Micrometer's MongoDB listeners for you when Actuator and a `MeterRegistry` are present. Open:

```plaintext
http://localhost:8080/actuator/metrics
```

and look for `mongodb.driver.*`. If they're there, you're done. Skip to Step 3.

If they're missing, check that the feature hasn't been turned off:

```properties
management.metrics.mongo.command.enabled=true
management.metrics.mongo.connectionpool.enabled=true
```

Both default to `true`. Setting both to `false` removes every `mongodb.*` series (I tried it), so it's worth ruling out. Property names can differ across Boot major versions, so check the reference docs for your version.

### Case B: you build your own `MongoClient`

This is common once you start tuning timeouts, read preferences or retry behavior. A hand-built client **bypasses Boot's auto-configuration**, so the listeners never get attached. You get no metrics and no error either. I checked: in the sample app, a hand-built client with no listeners worked perfectly and exported zero `mongodb.*` meters.

The fix is two listeners:

| Listener | What it records |
|---|---|
| `MongoMetricsCommandListener` | Latency and count per command (`find`, `insert`, `update`...) |
| `MongoMetricsConnectionPoolListener` | Pool size, checked-out connections, wait queue |

Here's a complete example using Spring Data MongoDB:

```java
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.config.AbstractMongoClientConfiguration;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsCommandListener;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsConnectionPoolListener;

@Configuration
public class MongoConfig extends AbstractMongoClientConfiguration {

    private final MeterRegistry meterRegistry;

    @Value("${spring.data.mongodb.uri}")
    private String mongoUri;

    @Value("${spring.data.mongodb.database}")
    private String databaseName;

    public MongoConfig(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected void configureClientSettings(MongoClientSettings.Builder builder) {
        builder
            .applyConnectionString(new ConnectionString(mongoUri))
            .readConcern(ReadConcern.MAJORITY)
            .writeConcern(WriteConcern.W1.withWTimeout(20, TimeUnit.SECONDS))
            .readPreference(ReadPreference.secondaryPreferred())
            .retryReads(true)
            .retryWrites(false)
            //  The two lines this article is about
            .addCommandListener(new MongoMetricsCommandListener(meterRegistry))
            .applyToConnectionPoolSettings(pool -> pool
                .maxWaitTime(1, TimeUnit.SECONDS)
                .addConnectionPoolListener(new MongoMetricsConnectionPoolListener(meterRegistry)));
    }

    @Override
    protected String getDatabaseName() {
        return databaseName;
    }
}
```

A few notes:

- **Only the two `.add...Listener` lines matter for metrics.** The read concern, write concern, read preference and timeouts are example tuning. Copy only what makes sense for your workload. Don't cargo-cult `retryWrites(false)` or `secondaryPreferred()` into an app that needs the opposite.
- **Overriding `configureClientSettings` is lighter than overriding `mongoClient()`.** Spring Data builds the client for you, so you only describe what's different.
- **If you already create a `MongoClient` bean by hand**, you only need to add the same two listener lines to your existing `MongoClientSettings` builder.
- **I ran the example above as written** (against an in-memory server, with the `spring.data.mongodb.*` properties it reads). It compiles and exports the metrics, and each insert is counted once.
- **Don't register the listeners twice.** Boot only attaches its listeners to the client it builds itself, so they won't stack on top of yours. But adding the same listener twice yourself does double-count: in my test, one insert showed up as a count of 2. Keep one source of truth.

---

## Step 3: See the metrics

Restart the app, make a few database calls, then check:

```bash
curl -s http://localhost:8080/actuator/metrics | tr ',' '\n' | grep mongodb
```

(The endpoint returns one long line of JSON, so a plain `grep` would print all of it. Splitting on commas first gives you just the names.)

You should see:

```plaintext
"mongodb.driver.commands"
"mongodb.driver.pool.checkedout"
"mongodb.driver.pool.checkoutfailed"
"mongodb.driver.pool.size"
"mongodb.driver.pool.waitqueuesize"
```

One thing that can confuse you: the pool gauges exist from startup (at 0), but `mongodb.driver.commands` only appears after your app has actually run its first command. No traffic, no timer.

Drill into one:

```bash
curl http://localhost:8080/actuator/metrics/mongodb.driver.pool.checkedout
```

In `/actuator/prometheus` the names turn into Prometheus style (dots become underscores, and timers get suffixes):

```prometheus
mongodb_driver_commands_seconds_count{collection="events",command="find",database="demo",status="SUCCESS",...}
mongodb_driver_commands_seconds_sum{collection="events",command="find",database="demo",status="SUCCESS",...}
mongodb_driver_commands_seconds_max{collection="events",command="find",...}
mongodb_driver_pool_size{cluster_id="...",server_address="...",}
mongodb_driver_pool_checkedout{...}
mongodb_driver_pool_waitqueuesize{...}
mongodb_driver_pool_checkoutfailed_total{...}
```

Exact tag names can vary slightly by Micrometer version, so check your own output. Two details from the sample app: a failed command gets its own series with `status="FAILED"`, and commands that don't target a collection get `collection="unknown"`.

---

## Step 4: Queries worth keeping

Here are a few starting points for Grafana panels and alerts.

**Average command latency, per command:**

```promql
sum by (command) (rate(mongodb_driver_commands_seconds_sum[5m]))
/
sum by (command) (rate(mongodb_driver_commands_seconds_count[5m]))
```

**Command error rate:**

```promql
sum(rate(mongodb_driver_commands_seconds_count{status="FAILED"}[5m]))
/
sum(rate(mongodb_driver_commands_seconds_count[5m]))
```

**Pool saturation.** Checked-out connections vs. open connections:

```promql
mongodb_driver_pool_checkedout / mongodb_driver_pool_size
```

Read this one carefully. `pool.size` is how many connections are open *right now*, not your configured maximum. The driver opens connections on demand: in the sample app it was 0 at startup, 1 after a single insert and 3 after 30 concurrent inserts, while the default maximum is 100. So this ratio can sit at 1.0 on a perfectly healthy, quiet service. It makes a fine graph, but a poor alert. If you want a true saturation number, divide by your configured `maxPoolSize` instead (100 is the driver default):

```promql
mongodb_driver_pool_checkedout / 100
```

**Anyone waiting for a connection.** This is the 3 a.m. query. It should be zero almost all the time:

```promql
max_over_time(mongodb_driver_pool_waitqueuesize[5m]) > 0
```

**Callers that gave up.** Each of these is a `MongoTimeoutException` from the top of this post:

```promql
increase(mongodb_driver_pool_checkoutfailed_total[5m]) > 0
```

### Want percentiles?

By default the command timer exports count, sum and max. For p95/p99 you need histogram buckets:

```properties
management.metrics.distribution.percentiles-histogram.mongodb.driver.commands=true
```

Then:

```promql
histogram_quantile(0.95,
  sum by (le, command) (rate(mongodb_driver_commands_seconds_bucket[5m])))
```

Buckets increase the number of time series. Turn this on deliberately and watch your Prometheus cardinality. To put a number on it: in the sample app, one insert plus one find produced 138 extra bucket series (69 for each command and collection combination), and that multiplies by every collection, server address and pod.

---

## Bonus: debug logging and per-request cost

Two handy tools for when metrics say "something's slow" and you need to know why.

**Driver debug logs:**

```properties
logging.level.org.mongodb.driver=DEBUG
```

It's chatty, so use it temporarily.

**Request cost on Azure Cosmos DB for MongoDB.** If your backend is Cosmos DB's Mongo API, you can ask for the Request Units consumed by the last operation on that connection:

```java
Document stats = mongoTemplate.executeCommand(new Document("getLastRequestStatistics", 1));
log.info("LastRequestStatistics: {}", stats.toJson());
```

This is a Cosmos-specific command and isn't available on vanilla MongoDB. It's useful for finding the query that's quietly eating your RU budget.

---

## How to read the numbers

| Symptom | Likely meaning |
|---|---|
| `checkedout` pinned at `size`, `waitqueuesize` > 0 | Pool too small, or connections held too long (slow queries, or holding a connection during other work) |
| `checkoutfailed` increasing | Callers are giving up waiting for a connection (the `MongoTimeoutException` at the top of this post) |
| Command latency up, pool healthy | The database or the network is slow, not your pool |
| `pool.size` constantly bouncing | Idle-timeout settings or load patterns are churning connections |
| Sudden `FAILED` commands | Check auth, failovers, throttling (429s on Cosmos), timeouts |

The point of client-side metrics is to cut your debugging time in half. You can immediately tell whether to blame the pool, the network or the database.

---

## Wrapping up

1. Add **Actuator + `micrometer-registry-prometheus`** and expose `/actuator/prometheus`.
2. If you use Boot's default Mongo client, check `/actuator/metrics`. The Mongo metrics may already be there.
3. If you build your own client, add **`MongoMetricsCommandListener`** and **`MongoMetricsConnectionPoolListener`**. This is the step people miss, because nothing fails when it's absent.
4. Alert on the **wait queue** and **failed checkouts**, and graph pool usage and command latency.

Two listeners, a handful of properties, and the next pool exhaustion shows up on a graph before it shows up in a customer complaint.

*If this helped, a clap or a follow goes a long way. Happy to hear what else you'd want instrumented in the comments.*

