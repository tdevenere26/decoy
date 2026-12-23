package it.poliba.decoy.collector;

import java.util.Properties;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Registra nel database le trappole descritte in traps.yaml (RF1). */
@Component
@Order(0)
public class TrapCatalog implements ApplicationRunner {

    private final JdbcClient db;

    public TrapCatalog(JdbcClient db) {
        this.db = db;
    }

    @Override
    public void run(ApplicationArguments args) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("traps.yaml"));
        Properties traps = yaml.getObject();
        for (String id : traps.stringPropertyNames()) {
            db.sql("INSERT INTO traps(trap_id, trap_type) VALUES (?, ?) ON CONFLICT (trap_id) DO NOTHING")
                    .params(id, traps.getProperty(id))
                    .update();
        }
    }
}
