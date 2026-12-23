package it.poliba.decoy.collector;

import it.poliba.decoy.collector.adapter.HoneytokenCatalog;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Catalogo degli honeytoken letto dalla tabella honeytokens (solo quelli non revocati). */
@Component
public class JdbcHoneytokenCatalog implements HoneytokenCatalog {

    private final JdbcClient db;

    public JdbcHoneytokenCatalog(JdbcClient db) {
        this.db = db;
    }

    @Override
    public Optional<String> location(String tokenId) {
        return db.sql("SELECT placed_in FROM honeytokens WHERE honeytoken_id = ? AND NOT revoked")
                .param(tokenId).query(String.class).optional();
    }
}
