package it.poliba.decoy.collector.adapter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Utilità comuni agli adattatori: costruzione dell'evento e lettura dei campi. */
final class Events {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private Events() {
    }

    /** Evento con i campi che ogni adattatore deve compilare. */
    static ObjectNode event(String timestamp, String eventType, String sourceIp) {
        ObjectNode e = JSON.createObjectNode();
        e.put("timestamp", timestamp);
        e.put("event_type", eventType);
        e.put("source_ip", sourceIp);
        e.putNull("session_id");
        e.putNull("honeytoken");
        return e;
    }

    static ObjectNode fingerprint(String userAgent, String sshBanner) {
        ObjectNode f = JSON.createObjectNode();
        if (userAgent == null) {
            f.putNull("user_agent");
        } else {
            f.put("user_agent", userAgent);
        }
        if (sshBanner == null) {
            f.putNull("ssh_banner");
        } else {
            f.put("ssh_banner", sshBanner);
        }
        return f;
    }

    /** La riga come oggetto JSON, altrimenti BadLineException. */
    static JsonNode parseObject(String line) {
        JsonNode n;
        try {
            n = JSON.readTree(line);
        } catch (RuntimeException ex) {
            throw new BadLineException("non è JSON");
        }
        if (n == null || !n.isObject()) {
            throw new BadLineException("non è un oggetto JSON");
        }
        return n;
    }

    /** Campo di testo obbligatorio. */
    static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isString() || v.asString().isEmpty()) {
            throw new BadLineException("campo mancante: " + field);
        }
        return v.asString();
    }

    /** Campo di testo facoltativo: null se manca o non è testo. */
    static String optText(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v != null && v.isString() ? v.asString() : null;
    }
}
