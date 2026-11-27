package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Archivio documenti. *** VULNERABILITÀ VOLUTA: PATH TRAVERSAL ***
 *
 * <p>Il nome del file viene unito alla cartella con {@code Paths.get(base, nome)} SENZA
 * normalizzare e SENZA controllare che il risultato resti dentro la cartella: con
 * {@code ../../etc/passwd} si esce. Il container contiene solo file esca (nessun segreto reale):
 * il path traversal è reale, ma ciò che espone è finto.
 *
 * <p>Alcune cartelle però "brucerebbero" l'esca, cioè farebbero capire all'attaccante che è un
 * honeypot: {@code /proc} (le variabili d'ambiente del processo), {@code /sys}, {@code /app} (il
 * jar del pannello) e la cartella degli eventi (i suoi stessi movimenti registrati). Per queste
 * la risposta è un normale 404, identico a quello di un file che non esiste, e l'evento porta
 * {@code "blocked": true}.
 */
@Controller
class DocumentiController {

    /** Oltre questa dimensione un file non viene inviato (es. /dev/zero o file enormi). */
    static final long MAX_BYTES = 5 * 1024 * 1024;

    private final Path base;
    private final EventLog events;
    private final List<Path> blocked;

    DocumentiController(@Value("${decoy.documents-dir}") String base,
            @Value("${decoy.blocked-paths}") List<String> blockedPaths,
            @Value("${decoy.events-file}") String eventsFile, EventLog events) {
        this.base = Path.of(base);
        this.events = events;
        List<Path> b = new ArrayList<>();
        for (String s : blockedPaths) {
            if (!s.isBlank()) {
                b.add(canonical(Path.of(s.trim())));
            }
        }
        b.add(canonical(Path.of(eventsFile).toAbsolutePath().getParent()));
        this.blocked = List.copyOf(b);
    }

    /** Percorso reale (link risolti) se esiste, altrimenti solo normalizzato. */
    private static Path canonical(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException e) {
            return p.toAbsolutePath().normalize();
        }
    }

    private boolean isBlocked(Path p) throws IOException {
        Path real = p.toRealPath(); // risolve "..", link simbolici e /proc/self
        return blocked.stream().anyMatch(real::startsWith);
    }

    @GetMapping("/documenti")
    String list(HttpServletRequest req, Model model) throws IOException {
        List<String> files;
        try (Stream<Path> s = Files.list(base)) {
            files = s.filter(Files::isRegularFile).map(p -> p.getFileName().toString())
                    .sorted().toList();
        }
        model.addAttribute("files", files);
        events.write(TrapEvent.PAGE_VIEW, req, Map.of("path", "/documenti"));
        return "documenti";
    }

    @GetMapping("/documenti/scarica")
    ResponseEntity<byte[]> download(@RequestParam String nome, HttpServletRequest req) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("nome", nome);
        try {
            // VULNERABILE: nessuna normalizzazione. Dentro il try perché un nome con il carattere
            // NUL ("../../etc/passwd%00.pdf") fa lanciare InvalidPathException: deve dare 404
            // con evento, non un 500 senza traccia.
            Path p = Paths.get(base.toString(), nome);
            ev.put("path", p.toString());
            if (Files.exists(p) && isBlocked(p)) {
                ev.put("found", false);
                ev.put("blocked", true);
                events.write(TrapEvent.DOWNLOAD, req, ev);
                return ResponseEntity.notFound().build();
            }
            boolean found = Files.isRegularFile(p) && Files.isReadable(p)
                    && Files.size(p) <= MAX_BYTES;
            ev.put("found", found);
            if (!found) {
                events.write(TrapEvent.DOWNLOAD, req, ev);
                return ResponseEntity.notFound().build();
            }
            byte[] data = Files.readAllBytes(p);
            ev.put("bytes", data.length);
            events.write(TrapEvent.DOWNLOAD, req, ev);
            String fileName = p.getFileName() == null ? "file" : p.getFileName().toString();
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            ContentDisposition.attachment().filename(fileName).build().toString())
                    .body(data);
        } catch (IOException | RuntimeException e) {
            ev.put("found", false);
            ev.put("error", e.getClass().getSimpleName());
            events.write(TrapEvent.DOWNLOAD, req, ev);
            return ResponseEntity.notFound().build();
        }
    }
}
