package io.eventreplay.scenario;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioLoaderTest {
    private static final String EVENT = "{eventId: '00000000-0000-4000-8000-000000000001', "
            + "type: order.created, timestamp: '2026-01-01T12:00:00Z', payload: {orderId: order-demo-001}}";
    private static final String VALID = """
            name: fictional order
            seed: 42
            events:
              - %s
            mutations: {shuffle: false, duplicateCount: 0, maxDelayMillis: 0}
            invariants: [orders.valid]
            """.formatted(EVENT);

    @TempDir
    Path directory;

    private final ScenarioLoader loader = new ScenarioLoader();

    @Test
    void loadsTheExampleWithOrderedEventsAndNestedPayloads() throws IOException {
        Scenario scenario = loader.load(Path.of("examples/order-payment.yaml"));

        assertEquals("fictional order and payment", scenario.name());
        assertEquals(42L, scenario.seed());
        assertEquals(2, scenario.events().size());
        var order = scenario.events().getFirst();
        var payment = scenario.events().getLast();
        assertEquals("order.created", order.type());
        assertEquals("payment.authorised", payment.type());
        assertEquals(Instant.parse("2026-01-01T12:00:00Z"), order.timestamp());
        assertNotEquals(order.eventId(), payment.eventId());
        assertEquals(order.payload().get("orderId"), payment.payload().get("orderId"));
        assertEquals(new BigDecimal("12.50"), payment.payload().get("amount"));
        Map<?, ?> item = (Map<?, ?>) ((List<?>) order.payload().get("items")).getFirst();
        assertEquals(Map.of("colour", "blue"), item.get("attributes"));
        assertTrue(order.payload().containsKey("note"));
        assertEquals(new MutationConfig(false, 1, 250), scenario.mutations());
        assertEquals(List.of("orders.payment-consistent", "payments.no-double-capture"), scenario.invariants());
    }

    @Test
    void loadsRepeatablyAndAllowsRepeatedEventIdentities() throws IOException {
        String yaml = VALID.replace("  - " + EVENT, "  - " + EVENT + "\n  - " + EVENT);
        Scenario first = load(yaml);
        Scenario second = load(yaml);

        assertEquals(first, second);
        assertEquals(2, first.events().size());
        assertEquals(first.events().getFirst(), first.events().getLast());
        assertEquals(first.events().getFirst().eventId(), first.events().getLast().eventId());
    }

    @Test
    void loadedScenarioAndNestedPayloadsCannotBeMutated() throws IOException {
        Scenario scenario = loader.load(Path.of("examples/order-payment.yaml"));
        var event = scenario.events().getFirst();
        List<?> items = (List<?>) event.payload().get("items");
        Map<?, ?> item = (Map<?, ?>) items.getFirst();
        Map<?, ?> attributes = (Map<?, ?>) item.get("attributes");
        assertAll(
                () -> assertThrows(UnsupportedOperationException.class, () -> scenario.events().clear()),
                () -> assertThrows(UnsupportedOperationException.class, () -> scenario.invariants().clear()),
                () -> assertThrows(UnsupportedOperationException.class, () -> event.payload().clear()),
                () -> assertThrows(UnsupportedOperationException.class, () -> items.clear()),
                () -> assertThrows(UnsupportedOperationException.class, () -> item.clear()),
                () -> assertThrows(UnsupportedOperationException.class, () -> attributes.clear()));
        assertEquals(scenario, loader.load(Path.of("examples/order-payment.yaml")));
    }

    @ParameterizedTest
    @MethodSource("missingFields")
    void rejectsMissingRequiredFields(String yaml, String field) {
        assertInvalid(yaml, field);
    }

    static Stream<Arguments> missingFields() {
        return Stream.of(
                Arguments.of(VALID.replace("name: fictional order\n", ""), "name"),
                Arguments.of(VALID.replace("seed: 42\n", ""), "seed"),
                Arguments.of(VALID.replace("events:\n  - " + EVENT + "\n", ""), "events"),
                Arguments.of(VALID.replace("mutations: {shuffle: false, duplicateCount: 0, maxDelayMillis: 0}\n", ""),
                        "mutations"),
                Arguments.of(VALID.replace("invariants: [orders.valid]\n", ""), "invariants"),
                Arguments.of(VALID.replace("eventId: '00000000-0000-4000-8000-000000000001', ", ""), "eventId"),
                Arguments.of(VALID.replace("type: order.created, ", ""), "type"),
                Arguments.of(VALID.replace("timestamp: '2026-01-01T12:00:00Z', ", ""), "timestamp"),
                Arguments.of(VALID.replace(
                        ", payload: {orderId: order-demo-001}", ""), "payload"),
                Arguments.of(VALID.replace("shuffle: false, ", ""), "shuffle"),
                Arguments.of(VALID.replace("duplicateCount: 0, ", ""), "duplicateCount"),
                Arguments.of(VALID.replace(", maxDelayMillis: 0", ""), "maxDelayMillis"));
    }

    @ParameterizedTest
    @MethodSource("invalidValues")
    void rejectsInvalidValuesWithoutCoercingTheirTypes(String oldValue, String newValue, String field) {
        assertInvalid(VALID.replace(oldValue, newValue), field);
    }

    static Stream<Arguments> invalidValues() {
        return Stream.of(
                Arguments.of("name: fictional order", "name: ' '", "name"),
                Arguments.of("name: fictional order", "name: 12", "name"),
                Arguments.of("name: fictional order", "name: null", "name"),
                Arguments.of("seed: 42", "seed: null", "seed"),
                Arguments.of("seed: 42", "seed: '42'", "seed"),
                Arguments.of("seed: 42", "seed: 1.5", "seed"),
                Arguments.of("seed: 42", "seed: 9223372036854775808", "seed"),
                Arguments.of("events:\n  - " + EVENT, "events: []", "events"),
                Arguments.of("events:\n  - " + EVENT, "events: null", "events"),
                Arguments.of("events:\n  - " + EVENT, "events: {}", "events"),
                Arguments.of("events:\n  - " + EVENT, "events: [null]", "timestamp"),
                Arguments.of("type: order.created", "type: ''", "type"),
                Arguments.of("type: order.created", "type: true", "type"),
                Arguments.of("'00000000-0000-4000-8000-000000000001'", "invalid-id", "eventId"),
                Arguments.of("payload: {orderId: order-demo-001}", "payload: []", "payload"),
                Arguments.of("payload: {orderId: order-demo-001}", "payload: null", "payload"),
                Arguments.of("shuffle: false", "shuffle: 'false'", "shuffle"),
                Arguments.of("shuffle: false", "shuffle: 1", "shuffle"),
                Arguments.of("duplicateCount: 0", "duplicateCount: -1", "duplicateCount"),
                Arguments.of("duplicateCount: 0", "duplicateCount: 101", "duplicateCount"),
                Arguments.of("duplicateCount: 0", "duplicateCount: 1.5", "duplicateCount"),
                Arguments.of("maxDelayMillis: 0", "maxDelayMillis: -1", "maxDelayMillis"),
                Arguments.of("maxDelayMillis: 0", "maxDelayMillis: 60001", "maxDelayMillis"),
                Arguments.of("maxDelayMillis: 0", "maxDelayMillis: null", "maxDelayMillis"),
                Arguments.of("invariants: [orders.valid]", "invariants: []", "invariants"),
                Arguments.of("invariants: [orders.valid]", "invariants: null", "invariants"),
                Arguments.of("invariants: [orders.valid]", "invariants: [null]", "invariants"),
                Arguments.of("invariants: [orders.valid]", "invariants: [123]", "invariants"),
                Arguments.of("invariants: [orders.valid]", "invariants: ['${execute()}']", "invariants"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"'not-a-date'", "'2026-13-01T12:00:00Z'", "'2026-01-01'",
            "'2026-01-01T12:00:00'", "42", "null", "[]"})
    void rejectsInvalidOrNonStringTimestamps(String timestamp) {
        assertInvalid(VALID.replace("'2026-01-01T12:00:00Z'", timestamp), "timestamp");
    }

    @Test
    void acceptsAnIsoTimestampWithAnExplicitOffset() throws IOException {
        Scenario scenario = load(VALID.replace("2026-01-01T12:00:00Z", "2026-01-01T13:00:00+01:00"));
        assertEquals(Instant.parse("2026-01-01T12:00:00Z"), scenario.events().getFirst().timestamp());
    }

    @ParameterizedTest
    @ValueSource(strings = {"sead: 7\n", "command: 'echo forbidden'\n", "'@class': java.lang.Runtime\n"})
    void rejectsUnknownRootConfiguration(String extra) {
        assertInvalid(VALID + extra, "Unrecognized field");
    }

    @Test
    void rejectsUnknownEventAndMutationOptions() {
        assertAll(
                () -> assertInvalid(VALID.replace("type: order.created", "typo: value, type: order.created"), "typo"),
                () -> assertInvalid(VALID.replace("shuffle: false", "drop: true, shuffle: false"), "drop"),
                () -> assertInvalid(VALID.replace("shuffle: false", "shufle: true, shuffle: false"), "shufle"));
    }

    @ParameterizedTest
    @MethodSource("duplicateKeys")
    void rejectsDuplicateMappingKeysAtEveryLevel(String yaml) {
        assertInvalid(yaml, "Duplicate field");
    }

    static Stream<String> duplicateKeys() {
        return Stream.of(VALID + "seed: 9\n",
                VALID.replace("shuffle: false", "shuffle: false, shuffle: true"),
                VALID.replace("type: order.created", "type: order.created, type: order.cancelled"),
                VALID.replace("payload: {orderId: order-demo-001}",
                        "payload: {nested: {quantity: 1, quantity: 2}}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "# comment only\n", "null", "[]", "plain scalar", "{name: [broken}",
            "name: x\n  unexpected: indent", "name: \"unterminated", "\u0000"})
    void rejectsEmptyNonMappingOrMalformedYaml(String yaml) {
        assertThrows(ScenarioValidationException.class, () -> load(yaml));
    }

    @Test
    void rejectsMultipleYamlDocuments() {
        assertInvalid(VALID + "---\n" + VALID, "one YAML document");
    }

    @ParameterizedTest
    @ValueSource(strings = {"&shared {value: 1}", "*missing", "!!java/object:java.lang.ProcessBuilder {}",
            "!!str value", "!!binary Zm9v", "!!set {one: null}", "{<<: {value: 1}}",
            "{12: value}", "{null: value}", "{true: value}", "{[one, two]: value}"})
    void rejectsUnsupportedYamlStructuresInPayloads(String payload) {
        assertThrows(ScenarioValidationException.class,
                () -> load(VALID.replace("{orderId: order-demo-001}", payload)));
    }

    @ParameterizedTest
    @ValueSource(strings = {".nan", ".inf", "-.inf"})
    void rejectsNonFinitePayloadNumbers(String value) {
        assertThrows(ScenarioValidationException.class,
                () -> load(VALID.replace("{orderId: order-demo-001}", "{value: " + value + "}")));
    }

    @Test
    void treatsClassAndCommandLikePayloadKeysAsInertData() throws IOException {
        String payload = "{'@class': java.lang.Runtime, command: 'echo fictional', nested: [null, true, 2]}";
        Scenario scenario = load(VALID.replace("{orderId: order-demo-001}", payload));
        assertEquals("java.lang.Runtime", scenario.events().getFirst().payload().get("@class"));
        assertEquals("echo fictional", scenario.events().getFirst().payload().get("command"));
    }

    @Test
    void limitsFileSizeDepthScalarLengthAndNumericLength() {
        assertAll(
                () -> assertInvalid("#".repeat(ScenarioLoader.MAX_FILE_BYTES + 1), "1 MiB"),
                () -> assertInvalid(VALID.replace("{orderId: order-demo-001}",
                        "{deep: " + "[".repeat(40) + "0" + "]".repeat(40) + "}"), "nesting"),
                () -> assertInvalid(VALID.replace("{orderId: order-demo-001}",
                        "{large: '" + "x".repeat(65_537) + "'}"), "scalar"),
                () -> assertInvalid(VALID.replace("{orderId: order-demo-001}",
                        "{large: " + "9".repeat(129) + "}"), "Number"));
    }

    @Test
    void limitsTokenCountsEvenForShallowCollections() {
        assertInvalid(VALID.replace("{orderId: order-demo-001}",
                "{values: [" + "0,".repeat(50_001) + "0]}"), "too many YAML tokens");
    }

    @Test
    void rejectsInvalidUtf8AndReportsUnreadableFilesSeparately() throws IOException {
        Path invalid = directory.resolve("encoding.yaml");
        Files.write(invalid, new byte[] {(byte) 0xc3, (byte) 0x28});
        assertTrue(assertThrows(ScenarioValidationException.class, () -> loader.load(invalid))
                .getMessage().contains("UTF-8"));
        assertThrows(IOException.class, () -> loader.load(directory.resolve("missing.yaml")));
    }

    @Test
    void providesAFieldPathForConfigurationErrorsAndCanBeReusedAfterFailure() throws IOException {
        var exception = assertThrows(ScenarioValidationException.class,
                () -> load(VALID.replace("duplicateCount: 0", "duplicateCount: -1")));
        assertTrue(exception.getMessage().contains("scenario.mutations"), exception.getMessage());
        assertTrue(exception.getMessage().contains("duplicateCount"), exception.getMessage());
        assertTrue(exception.getMessage().length() < 400);
        assertEquals("fictional order", load(VALID).name());
    }

    @Test
    void boundsErrorMessagesEvenForVeryLongUnknownFieldNames() {
        var exception = assertThrows(ScenarioValidationException.class,
                () -> load(VALID + "unexpected".repeat(1000) + ": value\n"));
        assertTrue(exception.getMessage().length() <= 240);
    }

    private Scenario load(String yaml) throws IOException {
        Path path = directory.resolve("scenario.yaml");
        Files.writeString(path, yaml, StandardCharsets.UTF_8);
        return loader.load(path);
    }

    private void assertInvalid(String yaml, String expectedMessage) {
        var exception = assertThrows(ScenarioValidationException.class, () -> load(yaml));
        assertTrue(exception.getMessage().contains(expectedMessage), exception.getMessage());
    }
}
