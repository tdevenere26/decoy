package it.poliba.decoy.sshproxy;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Trasforma in testo un flusso di byte UTF-8 che arriva a pezzi.
 *
 * <p>SSH consegna i dati in pacchetti: una lettera accentata (2 byte) può essere spezzata tra due
 * pacchetti. Questo decoder tiene da parte i byte di un carattere incompleto e li unisce al pezzo
 * successivo. I byte non validi diventano U+FFFD, così il file di registrazione resta UTF-8
 * valido anche se l'attaccante invia dati binari.
 *
 * <p>Non è thread-safe: ne serve uno per ciascuna direzione del flusso.
 */
final class Utf8StreamDecoder {

    private final CharsetDecoder decoder =
            StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);

    /** Byte di un carattere iniziato ma non ancora completo (al massimo 3). */
    private byte[] pending = new byte[0];

    String decode(byte[] buf, int off, int len) {
        ByteBuffer in = ByteBuffer.allocate(pending.length + len);
        in.put(pending).put(buf, off, len).flip();
        CharBuffer out = CharBuffer.allocate(in.remaining() + 1);
        // endOfInput=false: un carattere incompleto alla fine resta in "in" senza errori
        decoder.decode(in, out, false);
        pending = new byte[in.remaining()];
        in.get(pending);
        return out.flip().toString();
    }
}
