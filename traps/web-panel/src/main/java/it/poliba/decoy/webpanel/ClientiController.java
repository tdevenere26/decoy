package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Ricerca clienti. *** VULNERABILITÀ VOLUTA: SQL INJECTION ***
 *
 * <p>Il testo cercato viene CONCATENATO nella query invece di essere passato come parametro.
 * Chi scrive {@code ' UNION SELECT ...} può leggere altre tabelle. Esiste solo in questa esca e
 * colpisce solo dati finti; il ruolo del database "panel_app" ha solo SELECT e un timeout di 5 s,
 * quindi la SQL injection non può scrivere, cancellare, leggere file del server o bloccarlo.
 */
@Controller
class ClientiController {

    private final JdbcTemplate db;
    private final EventLog events;

    ClientiController(JdbcTemplate db, EventLog events) {
        this.db = db;
        this.events = events;
    }

    @GetMapping("/clienti")
    String search(@RequestParam(defaultValue = "") String q, HttpServletRequest req, Model model) {
        String sql = "SELECT id, ragione_sociale, citta, email FROM clienti "
                + "WHERE ragione_sociale ILIKE '%" + q + "%' ORDER BY ragione_sociale"; // VULNERABILE
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("q", q);
        try {
            List<Map<String, Object>> rows = db.queryForList(sql);
            model.addAttribute("righe", rows);
            ev.put("rows", rows.size());
        } catch (DataAccessException e) {
            // messaggio generico per l'utente; il tipo di errore va nell'evento (utile per capire
            // cosa stava provando l'attaccante)
            model.addAttribute("errore", "Errore nella ricerca");
            ev.put("error", e.getMostSpecificCause().getClass().getSimpleName());
        }
        model.addAttribute("q", q);
        events.write(TrapEvent.SEARCH, req.getRemoteAddr(), ev);
        return "clienti";
    }
}
