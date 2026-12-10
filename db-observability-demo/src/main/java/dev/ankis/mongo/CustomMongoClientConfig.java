package dev.ankis.mongo;

import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsCommandListener;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsConnectionPoolListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.mongo.MongoConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * "Case B": you build the MongoClient yourself. Boot backs off (its client is
 * @ConditionalOnMissingBean) and so do its metrics listeners, so you must add
 * them by hand. Flip demo.mongo.listeners=false to watch the metrics vanish.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("demo.mongo.custom-client")
class CustomMongoClientConfig {

    @Bean(destroyMethod = "close")
    MongoClient mongoClient(
            MongoConnectionDetails details,
            MeterRegistry registry,
            @Value("${demo.mongo.listeners:true}") boolean listeners) {
        MongoClientSettings.Builder settings = MongoClientSettings.builder()
                .applyConnectionString(details.getConnectionString());
        if (listeners) {
            settings.addCommandListener(new MongoMetricsCommandListener(registry));
            settings.applyToConnectionPoolSettings(
                    pool -> pool.addConnectionPoolListener(new MongoMetricsConnectionPoolListener(registry)));
        }
        return MongoClients.create(settings.build());
    }
}
