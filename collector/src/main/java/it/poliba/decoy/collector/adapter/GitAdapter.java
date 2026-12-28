package it.poliba.decoy.collector.adapter;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * Server Git esca: righe di access.log di Gitea, nel formato "combined" di Apache:
 * {@code IP - utente [data] "METODO percorso PROTOCOLLO" stato byte "referer" "user-agent"}.
 *
 * <ul>
 *   <li>inizio di un clone/fetch (info/refs, stato 200): {@code git_access};
 *   <li>inizio di un push (info/refs per git-receive-pack, stato 200): {@code git_access} con
 *       {@code action = push} e {@code outcome = tentato}. L'esito NON si conosce: Gitea lo decide
 *       dopo, in una richiesta interna, e a git risponde 200 anche quando rifiuta il push;
 *   <li>le richieste git-upload-pack/receive-pack che seguono: nessun evento (stesso clone o push);
 *   <li>le richieste da 127.0.0.1: nessun evento. Sono di Gitea verso sé stesso e del runner della
 *       pipeline (RF19), che stanno nello stesso container. Dalla rete quell'indirizzo non arriva;
 *   <li>login dal sito: 303 = riuscito ({@code login_success}), 200 = pagina con errore
 *       ({@code login_attempt});
 *   <li>401/403: {@code auth_denied}; 404: {@code recon_404}; il resto: {@code page_view}.
 * </ul>
 * Il primo 401 di ogni clone è la richiesta di credenziali del protocollo Git: diventa anch'esso
 * {@code auth_denied}, perché dalla riga non si distingue da una password sbagliata.
 * Limite noto: Gitea non mette i caratteri speciali tra virgolette nello user-agent; un
 * user-agent con virgolette può confondere gli ultimi due campi, mai IP, data, percorso e stato.
 */
@Component
public class GitAdapter implements LogAdapter {

    private static final Pattern LINE = Pattern.compile(
            "^(\\S+) \\S+ (\\S+) \\[([^\\]]+)\\] \"(\\S+) (\\S+) [^\"]*\" (\\d{3}) (\\S+) \"(.*)\" \"(.*)\"$");
    private static final Pattern GIT_HTTP = Pattern.compile(
            "^/([^/]+)/([^/]+?)(?:\\.git)?/(info/refs|git-upload-pack|git-receive-pack)$");
    // I millisecondi (ACCESS_LOG_TEMPLATE in traps/git/Dockerfile) servono a mettere in ordine gli
    // eventi di esche diverse nello stesso secondo. Le righe scritte prima non li hanno.
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("dd/MMM/yyyy:HH:mm:ss[.SSS] Z", Locale.ENGLISH);
    private static final int MAX_PATH = 2000;

    @Override
    public String trapType() {
        return "git";
    }

    @Override
    public Optional<ObjectNode> translate(String line) {
        Matcher m = LINE.matcher(line);
        if (!m.matches()) {
            throw new BadLineException("non è una riga di access.log");
        }
        String ip = m.group(1);
        String user = m.group(2).equals("-") ? null : m.group(2);
        String method = m.group(4);
        String uri = m.group(5);
        int status = Integer.parseInt(m.group(6));
        String userAgent = m.group(9).isEmpty() ? null : m.group(9);
        String path = uri.contains("?") ? uri.substring(0, uri.indexOf('?')) : uri;

        if (ip.equals("127.0.0.1")) {
            return Optional.empty();
        }

        String eventType;
        String repository = null;
        String action = null;
        Matcher g = GIT_HTTP.matcher(path);
        if (g.matches()) {
            repository = g.group(1) + "/" + g.group(2);
            boolean refs = g.group(3).equals("info/refs");
            if (status == 401 || status == 403) {
                eventType = "auth_denied";
            } else if (refs && status == 200) {
                eventType = "git_access";
                action = uri.contains("service=git-receive-pack") ? "push" : "clone_o_fetch";
            } else if (refs) {
                eventType = status == 404 ? "recon_404" : "page_view";
            } else {
                return Optional.empty(); // seguito dello stesso clone/push
            }
        } else if (method.equals("POST") && path.equals("/user/login")) {
            eventType = status == 303 ? "login_success" : "login_attempt";
        } else if (status == 401 || status == 403) {
            eventType = "auth_denied";
        } else if (status == 404) {
            eventType = "recon_404";
        } else {
            eventType = "page_view";
        }

        ObjectNode e = Events.event(timestamp(m.group(3)), eventType, ip);
        e.set("fingerprint", Events.fingerprint(userAgent, null));
        ObjectNode payload = e.putObject("payload");
        payload.put("method", method);
        payload.put("path", uri.length() > MAX_PATH ? uri.substring(0, MAX_PATH) : uri);
        payload.put("status", status);
        payload.put("username", user);
        if (repository != null) {
            payload.put("repository", repository);
        }
        if (action != null) {
            payload.put("action", action);
            if (action.equals("push")) {
                payload.put("outcome", "tentato");
            }
        }
        return Optional.of(e);
    }

    private static String timestamp(String t) {
        try {
            return ZonedDateTime.parse(t, TIME).toInstant().toString();
        } catch (DateTimeParseException ex) {
            throw new BadLineException("data di access.log non leggibile");
        }
    }
}
