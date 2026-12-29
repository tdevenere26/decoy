package it.poliba.decoy.collector;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Registra nel database le trappole descritte in traps.yaml (RF1) e quelle aggiunte come plugin: un file
 * YAML ciascuna in {@code decoy.collector.traps-dir}, che arriva con la cartella della trappola (RF2).
 */
@Component
@Order(0)
public class TrapCatalog implements ApplicationRunner {

    private final JdbcClient db;

    private final Resource file;
    private final Path pluginDir;

    public TrapCatalog(JdbcClient db, @Value("${decoy.collector.traps-file:classpath:traps.yaml}") Resource file,
            @Value("${decoy.collector.traps-dir}") Path pluginDir) {
        this.db = db;
        this.file = file;
        this.pluginDir = pluginDir;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        List<Resource> files = new ArrayList<>(List.of(file));
        if (Files.isDirectory(pluginDir)) {
            try (DirectoryStream<Path> plugins = Files.newDirectoryStream(pluginDir, "*.yaml")) {
                plugins.forEach(p -> files.add(new FileSystemResource(p)));
            }
        }
        yaml.setResources(files.toArray(Resource[]::new));
        Properties traps = yaml.getObject();
        for (String id : traps.stringPropertyNames()) {
            db.sql("INSERT INTO traps(trap_id, trap_type) VALUES (?, ?) ON CONFLICT (trap_id) DO NOTHING")
                    .params(id, traps.getProperty(id))
                    .update();
        }
    }
}
