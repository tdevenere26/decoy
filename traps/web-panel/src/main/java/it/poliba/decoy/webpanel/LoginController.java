package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Login del pannello. NON è vulnerabile: usa una query parametrizzata (il "?"). La vulnerabilità
 * voluta è solo nella ricerca clienti, così lo scenario è controllato.
 */
@Controller
class LoginController {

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
        List<String> roles = db.queryForList(
                "SELECT ruolo FROM utenti_pannello WHERE username = ? AND password = ?",
                String.class, username, password);
        if (roles.isEmpty()) {
            // la password tentata NON va nell'evento (come nel proxy SSH)
            events.write(TrapEvent.LOGIN_FAILED, req.getRemoteAddr(), Map.of("username", username));
            model.addAttribute("errore", "Credenziali non valide");
            return "login";
        }
        HttpSession old = req.getSession(false);
        if (old != null) {
            old.invalidate(); // nuova sessione dopo il login (niente session fixation)
        }
        HttpSession s = req.getSession(true);
        s.setAttribute(LoginRequired.SESSION_USER, username);
        s.setAttribute("ruolo", roles.get(0));
        events.write(TrapEvent.LOGIN_SUCCESS, req.getRemoteAddr(),
                Map.of("username", username, "ruolo", roles.get(0)));
        return "redirect:/";
    }

    @GetMapping("/logout")
    String logout(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) {
            events.write(TrapEvent.LOGOUT, req.getRemoteAddr(),
                    Map.of("username", String.valueOf(s.getAttribute(LoginRequired.SESSION_USER))));
            s.invalidate();
        }
        return "redirect:/login";
    }
}
