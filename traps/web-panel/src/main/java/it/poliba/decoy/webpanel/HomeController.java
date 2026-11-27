package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** Pagina iniziale dopo il login: qualche numero, per sembrare un gestionale vero. */
@Controller
class HomeController {

    private final JdbcTemplate db;
    private final EventLog events;

    HomeController(JdbcTemplate db, EventLog events) {
        this.db = db;
        this.events = events;
    }

    @GetMapping("/")
    String home(HttpServletRequest req, Model model) {
        model.addAttribute("clienti", db.queryForObject("SELECT count(*) FROM clienti", Long.class));
        model.addAttribute("ordiniAperti", db.queryForObject(
                "SELECT count(*) FROM ordini WHERE stato = 'in lavorazione'", Long.class));
        events.write(TrapEvent.PAGE_VIEW, req.getRemoteAddr(), Map.of("path", "/"));
        return "home";
    }
}
