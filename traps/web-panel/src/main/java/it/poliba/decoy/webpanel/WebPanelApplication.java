package it.poliba.decoy.webpanel;

import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Avvio del pannello web esca ("Gestionale interno"). */
@SpringBootApplication
@EnableScheduling
public class WebPanelApplication implements WebMvcConfigurer {

    private final EventLog events;

    public WebPanelApplication(EventLog events) {
        this.events = events;
    }

    public static void main(String[] args) {
        SpringApplication.run(WebPanelApplication.class, args);
    }

    @Bean
    static EventLog eventLog(@Value("${decoy.events-file}") String file) {
        return new EventLog(Path.of(file), "web-panel", Clock.systemUTC());
    }

    @Scheduled(initialDelayString = "${decoy.heartbeat-delay}", fixedDelayString = "${decoy.heartbeat-every}")
    void heartbeat() {
        events.heartbeat();
    }

    /** Tutte le pagine richiedono il login, tranne il login stesso, il logout e il foglio di stile. */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new LoginRequired(events))
                .addPathPatterns("/**")
                .excludePathPatterns("/login", "/logout", "/style.css", "/error");
    }
}
