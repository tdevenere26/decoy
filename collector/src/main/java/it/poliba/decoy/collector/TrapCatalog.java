package it.poliba.decoy.collector;

import java.util.Properties;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Registra nel database le trappole descritte in traps.yaml (RF1). */
@Component
@Order(0)
public class TrapCatalog implements ApplicationRunner {

    private final JdbcClient db;

    private final Resource file;

    public TrapCatalog(JdbcClient db, @Value("${decoy.collector.traps-file:classpath:traps.yaml}") Resource file) {
        this.db = db;
        this.file = file;
    }

    @Override
    public void run(ApplicationArguments args) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(file);
        Properties traps = yaml.getObject();
        for (String id : traps.stringPropertyNames()) {
            db.sql("INSERT INTO traps(trap_id, trap_type) VALUES (?, ?) ON CONFLICT (trap_id) DO NOTHING")
                    .params(id, traps.getProperty(id))
                    .update();
        }
    }
}
