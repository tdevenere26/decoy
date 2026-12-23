package it.poliba.decoy.collector;

import it.poliba.decoy.common.EventSchema;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Collettore degli eventi delle esche (RF9, RS3). */
@SpringBootApplication
@EnableConfigurationProperties(CollectorProperties.class)
public class CollectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(CollectorApplication.class, args);
    }

    @Bean
    EventSchema eventSchema() {
        return new EventSchema();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
