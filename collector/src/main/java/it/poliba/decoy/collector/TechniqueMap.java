package it.poliba.decoy.collector;

import java.util.Properties;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/** Assegna la tecnica MITRE ATT&CK in base al tipo di evento. */
@Component
public class TechniqueMap {

    private final Properties techniques;

    public TechniqueMap() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("technique_map.yaml"));
        this.techniques = yaml.getObject();
    }

    public void apply(ObjectNode event) {
        if (event.hasNonNull("mitre_technique")) {
            return;
        }
        String technique = techniques.getProperty(event.path("event_type").asString(""));
        if (technique != null) {
            event.put("mitre_technique", technique);
        }
    }
}
