package it.poliba.decoy.webpanel;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
        events.write(TrapEvent.ACCESS_DENIED, req.getRemoteAddr(),
                Map.of("path", req.getRequestURI()));
        res.sendRedirect("/login");
        return false;
    }
}
