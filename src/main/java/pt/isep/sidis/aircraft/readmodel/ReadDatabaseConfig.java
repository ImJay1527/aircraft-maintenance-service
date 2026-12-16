package pt.isep.sidis.aircraft.readmodel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

/**
 * Keeps MongoDB read-database timeouts short so queries fail fast and fall back
 * to the PostgreSQL write side whenever the read store is unavailable.
 */
@Configuration
@ConditionalOnProperty(name = "aisafe.read-model.enabled", havingValue = "true")
public class ReadDatabaseConfig {

    @Bean
    MongoClientSettingsBuilderCustomizer readDatabaseTimeouts(
            @Value("${aisafe.read-db.timeout-ms:2000}") int timeoutMs,
            @Value("${aisafe.read-db.read-timeout-ms:5000}") int readTimeoutMs) {
        return settings -> settings
                .applyToClusterSettings(c -> c.serverSelectionTimeout(timeoutMs, TimeUnit.MILLISECONDS))
                .applyToSocketSettings(s -> s.connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS));
    }
}
