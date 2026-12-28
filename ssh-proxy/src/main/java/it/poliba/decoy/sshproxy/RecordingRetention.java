package it.poliba.decoy.sshproxy;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Conservazione delle registrazioni (RS15): cancella i file .cast più vecchi del periodo configurato,
 * all'avvio e poi ogni ora. Lo fa il proxy perché è l'unico che può scrivere in quella cartella.
 *
 * <p>Conta l'ultima scrittura: una sessione ancora aperta non viene cancellata finché produce dati.
 */
final class RecordingRetention {

    private static final Logger LOG = LoggerFactory.getLogger(RecordingRetention.class);

    private final Path dir;
    private final Duration keep;
    private final Clock clock;

    /** @param keep per quanto si conserva; zero = non si cancella nulla */
    RecordingRetention(Path dir, Duration keep, Clock clock) {
        this.dir = dir;
        this.keep = keep;
        this.clock = clock;
    }

    void start() {
        if (keep.isZero()) {
            return;
        }
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("retention").factory());
        timer.scheduleWithFixedDelay(this::deleteExpired, 0, 1, TimeUnit.HOURS);
        LOG.info("registrazioni conservate per {}", keep);
    }

    /** @return quante registrazioni sono state cancellate */
    int deleteExpired() {
        if (keep.isZero()) {
            return 0;
        }
        Instant limit = clock.instant().minus(keep);
        int deleted = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.cast")) {
            for (Path file : files) {
                if (expired(file, limit) && Files.deleteIfExists(file)) {
                    deleted++;
                }
            }
        } catch (IOException | RuntimeException e) {
            // un errore non deve fermare i controlli successivi
            LOG.warn("conservazione delle registrazioni: {}", e.toString());
        }
        if (deleted > 0) {
            LOG.info("registrazioni scadute cancellate: {}", deleted);
        }
        return deleted;
    }

    private static boolean expired(Path file, Instant limit) throws IOException {
        try {
            return Files.getLastModifiedTime(file).toInstant().isBefore(limit);
        } catch (NoSuchFileException e) {
            return false;
        }
    }
}
