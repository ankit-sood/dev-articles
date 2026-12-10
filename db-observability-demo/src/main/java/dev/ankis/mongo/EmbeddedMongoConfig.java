package dev.ankis.mongo;

import com.mongodb.ConnectionString;
import de.bwaldvogel.mongo.MongoServer;
import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import org.springframework.boot.autoconfigure.mongo.MongoConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * An in-memory server that speaks the real Mongo wire protocol, so the real
 * driver (and its command + pool events) runs unchanged. Active unless the
 * "remote" profile is on.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!remote")
class EmbeddedMongoConfig {

    @Bean(destroyMethod = "shutdown")
    MongoServer mongoServer() {
        MongoServer server = new MongoServer(new MemoryBackend());
        server.bind();
        return server;
    }

    @Bean
    MongoConnectionDetails mongoConnectionDetails(MongoServer server) {
        ConnectionString connectionString = new ConnectionString(server.getConnectionString());
        return () -> connectionString;
    }
}
