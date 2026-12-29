package it.poliba.decoy.sshproxy;

import java.nio.file.Path;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Configurazione del proxy, letta dalle variabili d'ambiente (impostate in docker-compose.yml).
 *
 * @param listenPort porta su cui il proxy accetta gli attaccanti
 * @param targetHost nome dell'esca SSH sulla rete Docker (per esempio "ssh-trap")
 * @param targetPort porta SSH dell'esca
 * @param recordingsDir cartella dei file .cast (volume montato solo nel proxy)
 * @param eventsFile file degli eventi di sessione (JSON lines) letto da Fluent Bit
 * @param hostKeyFile chiave del server del proxy: deve restare uguale tra un riavvio e l'altro,
 *     altrimenti un attaccante che si ricollega vede l'avviso "host key changed"
 * @param serverIdentification versione annunciata ai client, uguale a quella di OpenSSH
 *     dell'esca, per non rivelare che davanti c'è un proxy Java
 * @param connectTimeout tempo massimo per connettersi e autenticarsi sull'esca
 * @param recordingsRetention per quanto si conservano le registrazioni (RS15), zero = per sempre
 * @param honeytokens valori che nelle registrazioni restano leggibili (RS17)
 */
record ProxyConfig(
        int listenPort,
        String targetHost,
        int targetPort,
        Path recordingsDir,
        Path eventsFile,
        Path hostKeyFile,
        String serverIdentification,
        Duration connectTimeout,
        Duration recordingsRetention,
        Honeytokens honeytokens) {

    static ProxyConfig fromEnv(Map<String, String> env) {
        String host = env.get("TARGET_HOST");
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("TARGET_HOST è obbligatoria");
        }
        return new ProxyConfig(
                port(env, "LISTEN_PORT", 2222),
                host,
                port(env, "TARGET_PORT", 22),
                Path.of(env.getOrDefault("RECORDINGS_DIR", "/recordings")),
                Path.of(env.getOrDefault("EVENTS_FILE", "/var/log/decoy/ssh/events.jsonl")),
                Path.of(env.getOrDefault("HOST_KEY_FILE", "/var/lib/ssh-proxy/hostkey.pem")),
                env.getOrDefault("SERVER_IDENTIFICATION", "OpenSSH_9.2p1 Debian-2+deb12u10"),
                Duration.ofSeconds(number(env, "CONNECT_TIMEOUT_SECONDS", 10)),
                period(env, "RECORDINGS_RETENTION"),
                Honeytokens.fromEnv(env));
    }

    /** Periodo ISO-8601, per esempio P90D; vuoto o PT0S = zero. */
    private static Duration period(Map<String, String> env, String name) {
        String v = env.get(name);
        if (v == null || v.isBlank()) {
            return Duration.ZERO;
        }
        try {
            Duration d = Duration.parse(v.trim());
            if (d.isNegative()) {
                throw new IllegalArgumentException(name + " non può essere negativo: " + v);
            }
            return d;
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(name + " non è un periodo ISO-8601 (per esempio P90D): " + v, e);
        }
    }

    private static int port(Map<String, String> env, String name, int def) {
        int p = number(env, name, def);
        if (p < 0 || p > 65535) {
            throw new IllegalArgumentException(name + " fuori intervallo: " + p);
        }
        return p;
    }

    private static int number(Map<String, String> env, String name, int def) {
        String v = env.get(name);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " non è un numero: " + v, e);
        }
    }
}
