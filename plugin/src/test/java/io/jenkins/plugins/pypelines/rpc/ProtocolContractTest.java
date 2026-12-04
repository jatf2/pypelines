package io.jenkins.plugins.pypelines.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ProtocolContractTest {

    private static final Path FIXTURES_ROOT =
            Path.of("..", "protocol", "v1", "fixtures").toAbsolutePath().normalize();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ProtocolCodec codec = new ProtocolCodec();

    static Stream<Path> validFixtures() throws IOException {
        return listJsonFiles(FIXTURES_ROOT.resolve("valid"));
    }

    static Stream<Path> invalidFixtures() throws IOException {
        return listJsonFiles(FIXTURES_ROOT.resolve("invalid"));
    }

    private static Stream<Path> listJsonFiles(Path dir) throws IOException {
        try (Stream<Path> paths = Files.list(dir)) {
            List<Path> sorted =
                    paths.filter(p -> p.toString().endsWith(".json")).sorted().toList();
            return sorted.stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validFixtures")
    void validFixtureRoundTripsCleanly(Path fixture) throws Exception {
        String raw = Files.readString(fixture, StandardCharsets.UTF_8);
        JsonNode expected = MAPPER.readTree(raw);

        RpcMessage decoded = codec.decode(raw);
        byte[] encoded = codec.encode(decoded);
        String encodedText = new String(encoded, StandardCharsets.UTF_8);

        assertTrue(encodedText.endsWith("\n"), "NDJSON frame must terminate with newline");
        assertEquals(
                -1,
                encodedText.substring(0, encodedText.length() - 1).indexOf('\n'),
                "NDJSON frame must be single-line");
        assertEquals(expected, MAPPER.readTree(encodedText));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFixtures")
    void invalidFixtureIsRejected(Path fixture) throws Exception {
        String raw = Files.readString(fixture, StandardCharsets.UTF_8);
        assertThrows(ProtocolException.class, () -> codec.decode(raw));
    }

    @Test
    void enforcesMaxFrameLimit() throws Exception {
        ProtocolCodec smallCodec = new ProtocolCodec(16);
        RpcMessage msg = new RpcMessage.Hello("11111111-1111-4111-8111-111111111111", "0.1.0", "3.12.3");
        assertThrows(ProtocolException.class, () -> smallCodec.encode(msg));

        byte[] full = codec.encode(msg);
        assertThrows(ProtocolException.class, () -> smallCodec.decode(full));
    }

    @Test
    void stepInvokeAllowsNullArgumentValues() throws Exception {
        String raw = """
                {"version":1,"id":"44444444-4444-4444-8444-444444444444","type":"step_invoke","step":"build","arguments":{"job":"downstream","parameters":{"OPTIONAL":null},"note":null},"parent_node_id":"3","branch_id":"main"}
                """;
        RpcMessage decoded = codec.decode(raw);
        byte[] encoded = codec.encode(decoded);
        assertEquals(MAPPER.readTree(raw), MAPPER.readTree(new String(encoded, StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsMalformedUtf8Bytes() {
        byte[] invalidUtf8 = new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0xFD, '\n'};
        assertThrows(ProtocolException.class, () -> codec.decode(invalidUtf8));
    }
}
