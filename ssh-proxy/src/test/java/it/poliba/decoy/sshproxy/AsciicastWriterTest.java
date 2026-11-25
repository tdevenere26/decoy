package it.poliba.decoy.sshproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AsciicastWriterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path dir;

    private final AtomicLong clock = new AtomicLong(0);

    private SessionMetadata meta(String user, String command) {
        return new SessionMetadata(
                UUID.fromString("11111111-2222-3333-4444-555555555555"),
                user, "10.20.0.5", 1764064800L, 120, 30, "xterm-256color", command);
    }

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void headerIsAsciicastV2() throws Exception {
        try (AsciicastWriter w = AsciicastWriter.create(dir, meta("admin", null), clock::get)) {
            JsonNode h = JSON.readTree(Files.readAllLines(w.file()).get(0));
            assertEquals(2, h.get("version").asInt());
            assertEquals(120, h.get("width").asInt());
            assertEquals(30, h.get("height").asInt());
            assertEquals(1764064800L, h.get("timestamp").asLong());
            assertEquals("xterm-256color", h.get("env").get("TERM").asString());
            assertTrue(h.get("title").asString().contains("admin@10.20.0.5"));
            assertFalse(h.has("command"));
        }
    }

    @Test
    void execCommandGoesInHeader() throws Exception {
        try (AsciicastWriter w = AsciicastWriter.create(dir, meta("admin", "id"), clock::get)) {
            JsonNode h = JSON.readTree(Files.readAllLines(w.file()).get(0));
            assertEquals("id", h.get("command").asString());
        }
    }

    @Test
    void eventsHaveRelativeTimeTypeAndEscapedData() throws Exception {
        try (AsciicastWriter w = AsciicastWriter.create(dir, meta("admin", null), clock::get)) {
            clock.set(500_000_000L); // 0,5 s
            w.input(b("ls\r"), 0, 3);
            clock.set(1_250_000_000L); // 1,25 s
            w.output(b("\u001b[1mfile\u001b[0m\r\n"), 0, b("\u001b[1mfile\u001b[0m\r\n").length);
            clock.set(2_000_000_000L);
            w.resize(100, 40);

            List<String> lines = Files.readAllLines(w.file()); // leggibile prima di close()
            assertEquals(4, lines.size());
            JsonNode in = JSON.readTree(lines.get(1));
            assertEquals(0.5, in.get(0).asDouble(), 1e-9);
            assertEquals("i", in.get(1).asString());
            assertEquals("ls\r", in.get(2).asString());

            JsonNode out = JSON.readTree(lines.get(2));
            assertEquals(1.25, out.get(0).asDouble(), 1e-9);
            assertEquals("o", out.get(1).asString());
            assertEquals("\u001b[1mfile\u001b[0m\r\n", out.get(2).asString());
            assertFalse(lines.get(2).contains("\u001b"), "ESC deve essere scritto come \\u001b");

            JsonNode r = JSON.readTree(lines.get(3));
            assertEquals("r", r.get(1).asString());
            assertEquals("100x40", r.get(2).asString());
        }
    }

    @Test
    void attackerControlledUsernameNeverReachesFileName() throws Exception {
        try (AsciicastWriter w =
                AsciicastWriter.create(dir, meta("../../etc/passwd", null), clock::get)) {
            assertEquals(dir, w.file().getParent());
            assertEquals("11111111-2222-3333-4444-555555555555.cast",
                    w.file().getFileName().toString());
        }
    }

    @Test
    void stdoutAndStderrHaveIndependentDecoders() throws Exception {
        try (AsciicastWriter w = AsciicastWriter.create(dir, meta("admin", null), clock::get)) {
            byte[] e = "è".getBytes(StandardCharsets.UTF_8);
            w.output(new byte[] {e[0]}, 0, 1);   // metà "è" su stdout
            w.error(b("err\n"), 0, 4);           // stderr nel mezzo
            w.output(new byte[] {e[1]}, 0, 1);   // seconda metà su stdout
            String all = Files.readString(w.file());
            assertTrue(all.contains("\"o\",\"err\\n\""), all);
            assertTrue(all.contains("\"o\",\"è\""), all);
            assertFalse(all.contains("\uFFFD") || all.contains("\\ufffd"), all);
        }
    }

    @Test
    void emptyChunksAreNotWritten() throws Exception {
        try (AsciicastWriter w = AsciicastWriter.create(dir, meta("admin", null), clock::get)) {
            w.output(new byte[0], 0, 0);
            assertEquals(1, Files.readAllLines(w.file()).size());
        }
    }
}
