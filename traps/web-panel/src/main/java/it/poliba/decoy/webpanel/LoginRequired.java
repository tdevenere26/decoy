package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.servlet.HandlerInterceptor;

/** Se non c'è un utente in sessione, registra il tentativo e rimanda al login. */
class LoginRequired implements HandlerInterceptor {

    static final String SESSION_USER = "utente";

    private final EventLog events;

    LoginRequired(EventLog events) {
        this.events = events;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler)
            throws Exception {
        var session = req.getSession(false);
        if (session != null && session.getAttribute(SESSION_USER) != null) {
            return true;
        }
        // anche il payload: uno scanner può attaccare (SQL injection, path traversal) senza login
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("path", req.getRequestURI());
        if (req.getQueryString() != null) {
            ev.put("query", req.getQueryString());
        }
        events.write(TrapEvent.ACCESS_DENIED, req, ev);
        res.sendRedirect("/login");
        return false;
    }
}
