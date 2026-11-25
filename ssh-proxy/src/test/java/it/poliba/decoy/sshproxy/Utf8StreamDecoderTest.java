package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class Utf8StreamDecoderTest {

    @Test
    void asciiPassthrough() {
        Utf8StreamDecoder d = new Utf8StreamDecoder();
        byte[] b = "ls -la\r\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("ls -la\r\n", d.decode(b, 0, b.length));
    }

    @Test
    void splitMultibyteAcrossChunks() {
        Utf8StreamDecoder d = new Utf8StreamDecoder();
        byte[] e = "è".getBytes(StandardCharsets.UTF_8); // C3 A8
        assertEquals("caff", d.decode(new byte[] {'c', 'a', 'f', 'f', e[0]}, 0, 5));
        assertEquals("è!", d.decode(new byte[] {e[1], '!'}, 0, 2));
    }

    @Test
    void invalidBytesBecomeReplacement() {
        Utf8StreamDecoder d = new Utf8StreamDecoder();
        assertEquals("a\uFFFDb", d.decode(new byte[] {'a', (byte) 0xFF, 'b'}, 0, 3));
    }

    @Test
    void respectsOffsetAndLength() {
        Utf8StreamDecoder d = new Utf8StreamDecoder();
        byte[] b = "xxabcxx".getBytes(StandardCharsets.UTF_8);
        assertEquals("abc", d.decode(b, 2, 3));
    }
}
