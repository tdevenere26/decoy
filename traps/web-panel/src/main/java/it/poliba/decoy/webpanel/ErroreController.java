package it.poliba.decoy.webpanel;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.ModelAndView;

/**
 * Pagina d'errore unica, sempre in HTML.
 *
 * <p>Senza questa classe Spring risponde con il suo JSON d'errore ({"timestamp":...,"status":404})
 * a chi non usa un browser (curl, script): un'impronta che rivela il framework. In più, una pagina
 * inesistente cercata da chi è già entrato (per esempio uno scanner di directory) lascia un evento.
 */
@Controller
class ErroreController implements ErrorController {

    private final EventLog events;

    ErroreController(EventLog events) {
        this.events = events;
    }

    @RequestMapping("/error")
    ModelAndView errore(HttpServletRequest req) {
        Object code = req.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        HttpStatus status = code instanceof Integer c ? HttpStatus.resolve(c) : null;
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        if (status == HttpStatus.NOT_FOUND) {
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("path", String.valueOf(req.getAttribute(RequestDispatcher.ERROR_REQUEST_URI)));
            Object q = req.getAttribute(RequestDispatcher.ERROR_QUERY_STRING);
            if (q == null) {
                q = req.getQueryString();
            }
            if (q != null) {
                ev.put("query", q);
            }
            events.write(TrapEvent.PAGE_NOT_FOUND, req, ev);
        }
        ModelAndView mv = new ModelAndView("error");
        mv.setStatus(status);
        return mv;
    }
}
