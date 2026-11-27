package it.poliba.decoy.webpanel;

/**
 * Tipi di evento del pannello web esca.
 *
 * <p>FORMATO PROVVISORIO: i nomi ("web.login.failed"...) e i campi in {@link EventLog} vanno
 * allineati allo schema evento di Libera (schemas/event.schema.json) quando sarà pronto. Tutto
 * il formato sta in queste due classi: il resto del pannello non va toccato.
 */
enum TrapEvent {
    LOGIN_SUCCESS("web.login.success"),
    LOGIN_FAILED("web.login.failed"),
    LOGOUT("web.logout"),
    PAGE_VIEW("web.page.view"),
    PAGE_NOT_FOUND("web.page.notfound"),
    SEARCH("web.search"),
    DOWNLOAD("web.download"),
    ACCESS_DENIED("web.access.denied");

    private final String code;

    TrapEvent(String code) {
        this.code = code;
    }

    String code() {
        return code;
    }
}
