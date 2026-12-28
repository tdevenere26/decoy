package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Login del pannello. *** VULNERABILITÀ VOLUTA: SQL INJECTION *** (RF27)
 *
 * <p>Utente e password vengono CONCATENATI nella query: con {@code admin' --} come utente si entra
 * senza conoscere la password. Valgono gli stessi limiti della ricerca clienti: solo dati finti,
 * ruolo del database con solo SELECT, 5 secondi al massimo per query.
 *
 * <p>La password digitata non va negli eventi. Se contiene una SQL injection l'evento porta
 * {@code password_injection: true}: chi raccoglie gli eventi sa dell'attacco senza vedere il testo.
 */
@Controller
class LoginController {

    private static final int MAX_NAME = 100;
    private static final Pattern INJECTION = Pattern.compile(
            "(?i)'.*(?:--|/\\*|;)|'[\\s)]*(?:\\|\\||\\b(?:or|and|union|like|having|order\\s+by|limit)\\b)",
            Pattern.DOTALL);

    private final JdbcTemplate db;
    private final EventLog events;

    LoginController(JdbcTemplate db, EventLog events) {
        this.db = db;
        this.events = events;
    }

    @GetMapping("/login")
    String form() {
        return "login";
    }

    @PostMapping("/login")
    String login(@RequestParam String username, @RequestParam String password,
            HttpServletRequest req, Model model) {
        String sql = "SELECT username, ruolo FROM utenti_pannello WHERE username = '" + username
                + "' AND password = '" + password + "'"; // VULNERABILE
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("username", username);
        if (looksLikeInjection(password)) {
            ev.put("password_injection", true);
        }
        List<Map<String, Object>> rows;
        try {
            rows = db.queryForList(sql);
        } catch (DataAccessException e) {
            // come nella ricerca: messaggio generico nella pagina, tipo di errore nell'evento
            ev.put("error", e.getMostSpecificCause().getClass().getSimpleName());
            events.write(TrapEvent.LOGIN_FAILED, req, ev);
            model.addAttribute("errore", "Errore durante l'accesso");
            return "login";
        }
        if (rows.isEmpty()) {
            events.write(TrapEvent.LOGIN_FAILED, req, ev);
            model.addAttribute("errore", "Credenziali non valide");
            return "login";
        }
        // l'utente è quello restituito dal database: con la SQL injection non è il testo digitato
        String user = text(rows.get(0).get("username"));
        String role = text(rows.get(0).get("ruolo"));
        HttpSession old = req.getSession(false);
        if (old != null) {
            old.invalidate(); // nuova sessione dopo il login (niente session fixation)
        }
        HttpSession s = req.getSession(true);
        s.setAttribute(LoginRequired.SESSION_USER, user);
        s.setAttribute("ruolo", role);
        ev.put("utente", user);
        ev.put("ruolo", role);
        events.write(TrapEvent.LOGIN_SUCCESS, req, ev);
        return "redirect:/";
    }

    /**
     * Un apostrofo seguito da una costruzione SQL o da un commento. Una password vera con un
     * apostrofo ("D'Amico26") non basta: fa fallire la query, ma non è un attacco.
     */
    static boolean looksLikeInjection(String password) {
        return INJECTION.matcher(password).find();
    }

    /** Valore della riga trovata: con una UNION può essere vuoto o enorme. */
    private static String text(Object value) {
        String t = String.valueOf(value);
        return t.length() <= MAX_NAME ? t : t.substring(0, MAX_NAME);
    }

    @GetMapping("/logout")
    String logout(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) {
            events.write(TrapEvent.LOGOUT, req,
                    Map.of("username", String.valueOf(s.getAttribute(LoginRequired.SESSION_USER))));
            s.invalidate();
        }
        return "redirect:/login";
    }
}
