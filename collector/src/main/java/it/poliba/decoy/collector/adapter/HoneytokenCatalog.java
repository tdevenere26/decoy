package it.poliba.decoy.collector.adapter;

import java.util.Optional;

/** Catalogo degli honeytoken: dove è stato piazzato ciascuno (tabella honeytokens). */
public interface HoneytokenCatalog {

    Optional<String> location(String tokenId);
}
