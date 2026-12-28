package it.poliba.decoy.collector;

import it.poliba.decoy.collector.correlation.CorrelationProperties;
import it.poliba.decoy.collector.integrity.ChainVerifier;
import it.poliba.decoy.common.EventSchema;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Collettore degli eventi delle esche (RF9, RS3). */
@SpringBootApplication
@EnableConfigurationProperties({CollectorProperties.class, CorrelationProperties.class})
@EnableScheduling
public class CollectorApplication {

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("verifica")) {
            System.exit(ChainVerifier.command());
        }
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
