package it.poliba.decoy.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Eventi nuovi in push (SSE). Ogni secondo legge gli eventi con seq maggiore dell'ultimo inviato;
 * l'id di ogni messaggio è il seq, così il browser che si riconnette riparte da Last-Event-ID.
 * Gli allarmi viaggiano sullo stesso canale come messaggi "alarms" (RF30): un allarme cresce mentre
 * l'attacco va avanti, quindi a ogni cambiamento si manda l'elenco intero, non solo quello nuovo.
 */
@RestController
@RequestMapping("/api")
public class StreamController {
    private final JdbcClient db;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    public StreamController(JdbcClient db) {
        this.db = db;
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId) {
        SseEmitter emitter = new SseEmitter(0L);
        long start = lastEventId != null ? lastEventId
                : db.sql("SELECT coalesce(max(seq), 0) FROM events").query(Long.class).single();
        AtomicLong last = new AtomicLong(start);
        AtomicReference<List<Map<String, Object>>> sent = new AtomicReference<>();
        ScheduledFuture<?> task = timer.scheduleWithFixedDelay(() -> {
            try {
                var rows = db.sql("SELECT " + DataController.EVENT_COLUMNS
                        + " FROM events WHERE seq > :seq ORDER BY seq LIMIT 100")
                        .param("seq", last.get()).query().listOfRows();
                for (var row : rows) {
                    long seq = ((Number) row.get("seq")).longValue();
                    emitter.send(SseEmitter.event().id(Long.toString(seq)).data(row));
                    last.set(seq);
                }
                var alarms = db.sql(DataController.ALARMS).query().listOfRows();
                if (!alarms.equals(sent.getAndSet(alarms))) {
                    emitter.send(SseEmitter.event().name("alarms").data(alarms));
                }
                if (rows.isEmpty()) {
                    emitter.send(SseEmitter.event().comment("ping"));
                }
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, 0, 1, TimeUnit.SECONDS);
        emitter.onCompletion(() -> task.cancel(false));
        emitter.onTimeout(() -> task.cancel(false));
        emitter.onError(e -> task.cancel(false));
        return emitter;
    }
}
